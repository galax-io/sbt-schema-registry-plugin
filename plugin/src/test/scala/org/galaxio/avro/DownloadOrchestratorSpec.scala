package org.galaxio.avro

import com.fasterxml.jackson.databind.ObjectMapper
import io.confluent.kafka.schemaregistry.client.rest.entities.{Schema, SchemaReference => ConfluentReference}
import io.confluent.kafka.schemaregistry.client.rest.exceptions.RestClientException
import io.confluent.kafka.schemaregistry.client.{SchemaMetadata, SchemaRegistryClient}
import org.mockito.Mockito.{times, verify, when}
import org.mockito.MockitoSugar
import org.mockito.invocation.InvocationOnMock
import org.scalatest.EitherValues._
import org.scalatest.OptionValues._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import sbt.util.{Level, Logger}

import java.io.IOException
import java.net.ConnectException
import java.nio.charset.StandardCharsets
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.{Files, Path}
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import scala.collection.mutable.ListBuffer
import scala.jdk.CollectionConverters._

class DownloadOrchestratorSpec extends AnyFlatSpec with Matchers with MockitoSugar {

  private val registryA = "http://registry-a:8081"
  private val registryB = "http://registry-b:8081"

  private def testLogger: Logger = mock[Logger]

  /** A logger that keeps what was logged, so a test can look at the lines the user sees. */
  private final class RecordingLogger extends Logger {
    private val logged                                    = ListBuffer.empty[(Level.Value, String)]
    def trace(t: => Throwable): Unit                      = ()
    def success(message: => String): Unit                 = ()
    def log(level: Level.Value, message: => String): Unit = synchronized { logged += (level -> message) }
    def lines(level: Level.Value): List[String]           = synchronized(logged.collect { case (`level`, m) => m }.toList)
    def infos: List[String]                               = lines(Level.Info)
    def warns: List[String]                               = lines(Level.Warn)
  }

  private def withTempDir(test: Path => Any): Unit = {
    val dir = Files.createTempDirectory("orchestrator-test")
    try test(dir)
    finally Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(Files.deleteIfExists)
  }

  private def schemaEntity(subject: String, version: Int, body: String): Schema =
    new Schema(subject, version, 1, "AVRO", Collections.emptyList(), body)

  private def metadata(version: Int, body: String): SchemaMetadata =
    new SchemaMetadata(1, version, "AVRO", Collections.emptyList(), body)

  private def config(dir: Path, subjects: Seq[RegistrySubject]): DownloadConfig =
    DownloadConfig(
      subjects = subjects,
      patterns = Seq.empty,
      incremental = true,
      parallelism = 1,
      retries = 0,
      resolveReferences = false,
      targetFolder = dir.resolve("avro"),
      manifestFile = dir.resolve("cache").resolve(".schema-versions.json"),
    )

  /** What the cache manifest holds now; empty while nothing has been written. */
  private def cacheOf(cfg: DownloadConfig): CacheManifest =
    if (Files.notExists(cfg.manifestFile)) CacheManifest.empty
    else CacheManifest.fromJson(new String(Files.readAllBytes(cfg.manifestFile), StandardCharsets.UTF_8)).value

  private def sha256Of(bytes: Array[Byte]): String =
    java.security.MessageDigest.getInstance("SHA-256").digest(bytes).map(b => f"${b & 0xff}%02x").mkString

  private def sha256Of(text: String): String = sha256Of(text.getBytes(StandardCharsets.UTF_8))

  private def bodyOf(subject: String, version: Int): String =
    s"""{"type":"record","name":"${subject.replace('-', '_')}V$version","fields":[]}"""

  /** A registry serving the given pinned versions of `subject`, each with its own body. */
  private def registryWith(subject: String, versions: Int*): SchemaRegistryClient = {
    val client = mock[SchemaRegistryClient]
    versions.foreach { v =>
      when(client.getByVersion(subject, v, false)).thenReturn(schemaEntity(subject, v, bodyOf(subject, v)))
      when(client.getSchemaMetadata(subject, v)).thenReturn(metadata(v, bodyOf(subject, v)))
    }
    client
  }

  private def fileOf(cfg: DownloadConfig, name: String): Path = cfg.targetFolder.resolve(name)

  private def readString(path: Path): String = new String(Files.readAllBytes(path), StandardCharsets.UTF_8)

  private def run(client: SchemaRegistryClient, cfg: DownloadConfig, url: String, logger: Logger): DownloadSummary =
    DownloadOrchestrator.runForRegistry(client, cfg, url, logger).value

  private def counts(summary: DownloadSummary): (Int, Int, Int) = (summary.succeeded, summary.skipped, summary.failed.size)

  // --- US1: v3 → v4 → v3 downloads each version once ---

  for (resolve <- Seq(false, true)) {
    val mode = if (resolve) "with reference resolution" else "without reference resolution"

    "DownloadOrchestrator.runForRegistry" should s"download the body of each pinned version once over v3 → v4 → v3 ($mode)" in withTempDir {
      dir =>
        val client = registryWith("order-value", 3, 4)
        val base   = config(dir, Nil).copy(resolveReferences = resolve)
        val logger = new RecordingLogger

        val first = run(client, base.copy(subjects = Seq(RegistrySubject("order-value", 3))), registryA, logger)
        readString(fileOf(base, "order-value-3.avsc")) shouldBe bodyOf("order-value", 3)
        cacheOf(base).entry(registryA, "order-value", 3) should not be empty

        val second = run(client, base.copy(subjects = Seq(RegistrySubject("order-value", 4))), registryA, logger)
        Files.exists(fileOf(base, "order-value-3.avsc")) shouldBe true
        cacheOf(base).entry(registryA, "order-value", 3) should not be empty
        cacheOf(base).entry(registryA, "order-value", 4) should not be empty

        val third = run(client, base.copy(subjects = Seq(RegistrySubject("order-value", 3))), registryA, logger)

        List(first, second, third).map(counts) shouldBe List((1, 0, 0), (1, 0, 0), (0, 1, 0))
        verify(client, times(1)).getByVersion("order-value", 3, false)
        verify(client, times(1)).getByVersion("order-value", 4, false)
    }

    it should s"take a version from disk on a repeated run without changes ($mode)" in withTempDir { dir =>
      val client = registryWith("order-value", 3)
      val cfg    = config(dir, Seq(RegistrySubject("order-value", 3))).copy(resolveReferences = resolve)
      val logger = new RecordingLogger

      run(client, cfg, registryA, logger)
      val again = run(client, cfg, registryA, logger)

      counts(again) shouldBe ((0, 1, 0))
      verify(client, times(1)).getByVersion("order-value", 3, false)
      logger.infos should contain("order-value v3 → up to date")
    }
  }

  it should "download each version of a latest subject once over v3 → v4 → v3" in withTempDir { dir =>
    val client = mock[SchemaRegistryClient]
    var latest = 3
    when(client.getLatestSchemaMetadata("order-value"))
      .thenAnswer((_: InvocationOnMock) => metadata(latest, bodyOf("order-value", latest)))
    val cfg    = config(dir, Seq(RegistrySubject.latest("order-value")))
    val logger = new RecordingLogger

    val first  = run(client, cfg, registryA, logger)
    latest = 4
    val second = run(client, cfg, registryA, logger)
    latest = 3
    val third  = run(client, cfg, registryA, logger)

    List(first, second, third).map(counts) shouldBe List((1, 0, 0), (1, 0, 0), (0, 1, 0))
    cacheOf(cfg).entry(registryA, "order-value", 3) should not be empty
    cacheOf(cfg).entry(registryA, "order-value", 4) should not be empty
  }

  it should "not use the cache when the registry gives no number for a latest subject, and say so" in withTempDir { dir =>
    val client      = mock[SchemaRegistryClient]
    var failedCheck = false
    // The number check is one call without retries; the download itself is retried.
    when(client.getLatestSchemaMetadata("order-value")).thenAnswer((_: InvocationOnMock) =>
      if (failedCheck) {
        failedCheck = false
        throw new IOException("hiccup")
      } else metadata(3, bodyOf("order-value", 3)),
    )
    val cfg         = config(dir, Seq(RegistrySubject.latest("order-value"))).copy(retries = 1)
    run(client, cfg, registryA, new RecordingLogger)

    failedCheck = true
    val logger  = new RecordingLogger
    val summary = run(client, cfg, registryA, logger)

    counts(summary) shouldBe ((1, 0, 0))
    logger.infos should contain("order-value: version check failed, re-downloading")
  }

  // --- FR-002: a record holds the hash of the bytes written and the version the registry returned ---

  it should "record the SHA-256 of the written body and the file name" in withTempDir { dir =>
    val client = registryWith("order-value", 3)
    val cfg    = config(dir, Seq(RegistrySubject("order-value", 3)))
    run(client, cfg, registryA, new RecordingLogger)

    val entry = cacheOf(cfg).entry(registryA, "order-value", 3).value
    entry.sha256 shouldBe sha256Of(bodyOf("order-value", 3))
    entry.file shouldBe "order-value-3.avsc"
  }

  it should "record the version the registry returned for a latest subject, not the one it announced first" in withTempDir {
    dir =>
      val client = mock[SchemaRegistryClient]
      var calls  = 0
      // First call: the number check says 4. Second call: the download, by which time the registry has v5.
      when(client.getLatestSchemaMetadata("order-value")).thenAnswer((_: InvocationOnMock) => {
        calls += 1
        val v = if (calls == 1) 4 else 5
        metadata(v, bodyOf("order-value", v))
      })
      val cfg    = config(dir, Seq(RegistrySubject.latest("order-value")))
      run(client, cfg, registryA, new RecordingLogger)

      cacheOf(cfg).entry(registryA, "order-value", 5) should not be empty
      cacheOf(cfg).entry(registryA, "order-value", 4) shouldBe empty
  }

  // --- US2: a version is taken from disk only when the file still matches its record ---

  private def confirmedV3(dir: Path): (SchemaRegistryClient, DownloadConfig) = {
    val client = registryWith("order-value", 3)
    val cfg    = config(dir, Seq(RegistrySubject("order-value", 3)))
    run(client, cfg, registryA, new RecordingLogger)
    (client, cfg)
  }

  private def nextRunDownloadsNothing(client: SchemaRegistryClient, cfg: DownloadConfig): Unit =
    counts(run(client, cfg, registryA, new RecordingLogger)) shouldBe ((0, 1, 0))

  it should "download again, and say why, when the cached file was deleted" in withTempDir { dir =>
    val (client, cfg) = confirmedV3(dir)
    Files.delete(fileOf(cfg, "order-value-3.avsc"))
    val logger        = new RecordingLogger

    counts(run(client, cfg, registryA, logger)) shouldBe ((1, 0, 0))

    readString(fileOf(cfg, "order-value-3.avsc")) shouldBe bodyOf("order-value", 3)
    logger.infos should contain("order-value: v3: cached file order-value-3.avsc is missing")
    verify(client, times(2)).getByVersion("order-value", 3, false)
    nextRunDownloadsNothing(client, cfg)
  }

  it should "download again, and say why, when one byte of the cached file changed" in withTempDir { dir =>
    val (client, cfg) = confirmedV3(dir)
    val file          = fileOf(cfg, "order-value-3.avsc")
    val bytes         = Files.readAllBytes(file)
    bytes(0) = (bytes(0) ^ 1).toByte
    Files.write(file, bytes)
    val logger        = new RecordingLogger

    counts(run(client, cfg, registryA, logger)) shouldBe ((1, 0, 0))

    readString(file) shouldBe bodyOf("order-value", 3)
    logger.infos should contain("order-value: v3: cached file order-value-3.avsc does not match its SHA-256")
    nextRunDownloadsNothing(client, cfg)
  }

  it should "download again, and say why, when the cached file cannot be read" in withTempDir { dir =>
    val (client, cfg) = confirmedV3(dir)
    val file          = fileOf(cfg, "order-value-3.avsc")
    val logger        = new RecordingLogger
    assume(file.getFileSystem.supportedFileAttributeViews.contains("posix"))
    try {
      Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("-w-------"))
      assume(!Files.isReadable(file))

      counts(run(client, cfg, registryA, logger)) shouldBe ((1, 0, 0))

      logger.infos.exists(_.startsWith("order-value: v3: cached file order-value-3.avsc could not be read")) shouldBe true
      Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"))
      Files.readAllBytes(file) shouldBe bodyOf("order-value", 3).getBytes(StandardCharsets.UTF_8)
      cacheOf(cfg).entry(registryA, "order-value", 3).value.sha256 shouldBe sha256Of(bodyOf("order-value", 3))
    } finally Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"))
  }

  it should "download a confirmed version into a new target folder that has no file" in withTempDir { dir =>
    val (client, cfg) = confirmedV3(dir)
    val moved         = cfg.copy(targetFolder = dir.resolve("avro-new"))
    val logger        = new RecordingLogger

    counts(run(client, moved, registryA, logger)) shouldBe ((1, 0, 0))

    readString(fileOf(moved, "order-value-3.avsc")) shouldBe bodyOf("order-value", 3)
    logger.infos should contain("order-value: v3: cached file order-value-3.avsc is missing")
  }

  it should "treat a 1.10.4 manifest as no cache: one download, no warning, a manifest in the new format" in withTempDir {
    dir =>
      val client = registryWith("order-value", 3)
      val cfg    = config(dir, Seq(RegistrySubject("order-value", 3)))
      Files.createDirectories(cfg.manifestFile.getParent)
      Files.write(cfg.manifestFile, VersionManifest(Map("order-value" -> 3)).toJson.getBytes(StandardCharsets.UTF_8))
      Files.createDirectories(cfg.targetFolder)
      Files.write(fileOf(cfg, "order-value-3.avsc"), bodyOf("order-value", 3).getBytes(StandardCharsets.UTF_8))
      val logger = new RecordingLogger

      counts(run(client, cfg, registryA, logger)) shouldBe ((1, 0, 0))

      logger.warns shouldBe empty
      logger.infos should contain("order-value: v3: no verified cache entry")
      cacheOf(cfg).entry(registryA, "order-value", 3) should not be empty
      nextRunDownloadsNothing(client, cfg)
  }

  it should "take a confirmed version with an intact file from disk without asking the registry for it" in withTempDir { dir =>
    val (client, cfg) = confirmedV3(dir)
    val logger        = new RecordingLogger

    counts(run(client, cfg, registryA, logger)) shouldBe ((0, 1, 0))

    verify(client, times(1)).getByVersion("order-value", 3, false)
    logger.infos should contain("order-value v3 → up to date")
  }

  // --- US3: the registry is part of the key ---

  private def registryBodies(body: String): SchemaRegistryClient = {
    val client = mock[SchemaRegistryClient]
    when(client.getByVersion("order-value", 3, false)).thenReturn(schemaEntity("order-value", 3, body))
    client
  }

  it should "not take a version recorded for another registry" in withTempDir { dir =>
    val a   = registryBodies("""{"type":"string","doc":"from A"}""")
    val b   = registryBodies("""{"type":"string","doc":"from B"}""")
    val cfg = config(dir, Seq(RegistrySubject("order-value", 3)))

    run(a, cfg, registryA, new RecordingLogger)
    counts(run(b, cfg, registryB, new RecordingLogger)) shouldBe ((1, 0, 0))

    verify(b, times(1)).getByVersion("order-value", 3, false)
    readString(fileOf(cfg, "order-value-3.avsc")) shouldBe """{"type":"string","doc":"from B"}"""
  }

  it should "not take a version recorded for another logical cluster of the same registry" in withTempDir { dir =>
    val one = registryBodies("""{"type":"string","doc":"from cluster 1"}""")
    val two = registryBodies("""{"type":"string","doc":"from cluster 2"}""")
    val cfg = config(dir, Seq(RegistrySubject("order-value", 3)))

    def runOn(client: SchemaRegistryClient, cluster: String): DownloadSummary =
      DownloadOrchestrator
        .runForRegistry(client, cfg, registryA, new RecordingLogger, Map("bearer.auth.logical.cluster" -> cluster))
        .value

    runOn(one, "lsrc-1")
    counts(runOn(two, "lsrc-2")) shouldBe ((1, 0, 0))

    verify(two, times(1)).getByVersion("order-value", 3, false)
    readString(fileOf(cfg, "order-value-3.avsc")) shouldBe """{"type":"string","doc":"from cluster 2"}"""
  }

  it should "download from the first registry again after another registry replaced the file" in withTempDir { dir =>
    val a   = registryBodies("""{"type":"string","doc":"from A"}""")
    val b   = registryBodies("""{"type":"string","doc":"from B"}""")
    val cfg = config(dir, Seq(RegistrySubject("order-value", 3)))

    run(a, cfg, registryA, new RecordingLogger)
    run(b, cfg, registryB, new RecordingLogger)
    counts(run(a, cfg, registryA, new RecordingLogger)) shouldBe ((1, 0, 0))

    verify(a, times(2)).getByVersion("order-value", 3, false)
    readString(fileOf(cfg, "order-value-3.avsc")) shouldBe """{"type":"string","doc":"from A"}"""
  }

  it should "download from a second registry even when both serve the same bytes" in withTempDir { dir =>
    val a   = registryBodies("""{"type":"string"}""")
    val b   = registryBodies("""{"type":"string"}""")
    val cfg = config(dir, Seq(RegistrySubject("order-value", 3)))

    run(a, cfg, registryA, new RecordingLogger)
    counts(run(b, cfg, registryB, new RecordingLogger)) shouldBe ((1, 0, 0))

    verify(b, times(1)).getByVersion("order-value", 3, false)
  }

  it should "key the cache by the registry address without credentials and keep them out of the manifest" in withTempDir {
    dir =>
      val client = registryWith("order-value", 3)
      val cfg    = config(dir, Seq(RegistrySubject("order-value", 3)))

      run(client, cfg, "https://user:secret@registry.example:8081", new RecordingLogger)

      cacheOf(cfg).entry("https://registry.example:8081", "order-value", 3) should not be empty
      val text    = new String(Files.readAllBytes(cfg.manifestFile), StandardCharsets.UTF_8)
      text should not include "secret"
      val entries = new ObjectMapper().readTree(text).get("schemaCache").get("entries").elements().asScala.toList
      entries.map(_.size()) shouldBe List(5)
  }

  // --- US4: a failed download confirms nothing ---

  it should "not confirm a changed file when its version cannot be read again" in withTempDir { dir =>
    val (_, cfg) = confirmedV3(dir)
    val file     = fileOf(cfg, "order-value-3.avsc")
    Files.write(file, "tampered".getBytes(StandardCharsets.UTF_8))
    val down     = mock[SchemaRegistryClient]
    when(down.getByVersion("order-value", 3, false)).thenThrow(new IOException("down"))

    val failed = run(down, cfg.copy(retries = 1), registryA, new RecordingLogger)

    counts(failed) shouldBe ((0, 0, 1))
    readString(file) shouldBe "tampered"
    val working = registryWith("order-value", 3)
    counts(run(working, cfg, registryA, new RecordingLogger)) shouldBe ((1, 0, 0))
    readString(file) shouldBe bodyOf("order-value", 3)
  }

  it should "write no record for a version whose read fails" in withTempDir { dir =>
    val client = mock[SchemaRegistryClient]
    when(client.getByVersion("order-value", 5, false)).thenThrow(new IOException("down"))
    val cfg    = config(dir, Seq(RegistrySubject("order-value", 5)))

    counts(run(client, cfg, registryA, new RecordingLogger)) shouldBe ((0, 0, 1))

    cacheOf(cfg).entry(registryA, "order-value", 5) shouldBe empty
  }

  it should "write no record for a version that cannot be written" in withTempDir { dir =>
    val client = registryWith("order-value", 5)
    val cfg    = config(dir, Seq(RegistrySubject("order-value", 5)))
    Files.createDirectories(fileOf(cfg, "order-value-5.avsc"))

    counts(run(client, cfg, registryA, new RecordingLogger)) shouldBe ((0, 0, 1))

    cacheOf(cfg).entry(registryA, "order-value", 5) shouldBe empty
  }

  it should "confirm the versions of a run that succeeded and not the one that failed" in withTempDir { dir =>
    val client = registryWith("order-value", 3)
    when(client.getByVersion("customer", 5, false)).thenThrow(new IOException("down"))
    val cfg    = config(dir, Seq(RegistrySubject("order-value", 3), RegistrySubject("customer", 5)))

    val summary = run(client, cfg, registryA, new RecordingLogger)

    summary.failed.map(_._1.name) shouldBe List("customer")
    cacheOf(cfg).entry(registryA, "order-value", 3) should not be empty
    cacheOf(cfg).entry(registryA, "customer", 5) shouldBe empty
  }

  // --- The cases that existed before, restated for the cache by version ---

  it should "record only the subjects that downloaded successfully" in withTempDir { dir =>
    val client = mock[SchemaRegistryClient]
    when(client.getByVersion("good", 1, false)).thenReturn(schemaEntity("good", 1, """{"type":"string"}"""))
    when(client.getByVersion("bad", 1, false)).thenThrow(new IOException("boom"))

    val cfg     = config(dir, Seq(RegistrySubject("good", 1), RegistrySubject("bad", 1)))
    val summary = run(client, cfg, registryA, testLogger)

    summary.succeeded shouldBe 1
    summary.skipped shouldBe 0
    summary.failed.map(_._1.name) shouldBe List("bad")

    Files.exists(cfg.targetFolder.resolve("good-1.avsc")) shouldBe true
    Files.exists(cfg.targetFolder.resolve("bad-1.avsc")) shouldBe false
    cacheOf(cfg).entry(registryA, "good", 1) should not be empty
    cacheOf(cfg).entry(registryA, "bad", 1) shouldBe empty
  }

  it should "re-download everything and warn when the manifest is corrupted" in withTempDir { dir =>
    val client = mock[SchemaRegistryClient]
    when(client.getByVersion("svc", 1, false)).thenReturn(schemaEntity("svc", 1, """{"type":"int"}"""))

    val cfg = config(dir, Seq(RegistrySubject("svc", 1)))
    Files.createDirectories(cfg.manifestFile.getParent)
    Files.write(cfg.manifestFile, "not json at all".getBytes(StandardCharsets.UTF_8))

    val logger  = testLogger
    val summary = run(client, cfg, registryA, logger)

    summary.succeeded shouldBe 1
    verify(logger).warn("Version manifest corrupted, re-downloading all schemas")
    cacheOf(cfg).entry(registryA, "svc", 1) should not be empty
  }

  it should "record the version actually downloaded for divergent pinned versions of one subject" in withTempDir { dir =>
    val client = mock[SchemaRegistryClient]
    // Same subject name, two pinned versions: v1 succeeds, v2 fails. Only v1 may be recorded.
    when(client.getByVersion("dup", 1, false)).thenReturn(schemaEntity("dup", 1, """{"type":"string"}"""))
    when(client.getByVersion("dup", 2, false)).thenThrow(new IOException("v2 gone"))

    val cfg     = config(dir, Seq(RegistrySubject("dup", 1), RegistrySubject("dup", 2)))
    val summary = run(client, cfg, registryA, testLogger)

    summary.succeeded shouldBe 1
    summary.failed.map(_._1) shouldBe List(RegistrySubject.Pinned("dup", 2))
    cacheOf(cfg).entry(registryA, "dup", 1) should not be empty
    cacheOf(cfg).entry(registryA, "dup", 2) shouldBe empty
  }

  it should "return Left for an out-of-range parallelism without touching the registry" in withTempDir { dir =>
    val client = mock[SchemaRegistryClient]
    val cfg    = config(dir, Seq(RegistrySubject("x", 1))).copy(parallelism = 99)
    DownloadOrchestrator.run(client, cfg, testLogger).left.value shouldBe a[DownloadError.InvalidParallelism]
  }

  it should "return Left for an out-of-range retry count" in withTempDir { dir =>
    val client = mock[SchemaRegistryClient]
    val cfg    = config(dir, Seq(RegistrySubject("x", 1))).copy(retries = -1)
    DownloadOrchestrator.run(client, cfg, testLogger).left.value shouldBe a[DownloadError.InvalidRetryConfig]
  }

  it should "stay a single method a caller can pass on as a value" in withTempDir { dir =>
    // Source compatibility with 1.10.4: a second `run` would make this an ambiguous reference.
    // The `_` is what a Scala 2.12 caller writes; Scala 3 only calls it unnecessary.
    @scala.annotation.nowarn("msg=eta-expansion")
    val passedOn = DownloadOrchestrator.run _
    val cfg      = config(dir, Seq(RegistrySubject("x", 1))).copy(retries = -1)
    passedOn(mock[SchemaRegistryClient], cfg, testLogger).left.value shouldBe a[DownloadError.InvalidRetryConfig]
  }

  it should "fail fast with Left when a subject pattern is an invalid regex" in withTempDir { dir =>
    val client = mock[SchemaRegistryClient]
    val cfg    = config(dir, Seq.empty).copy(patterns = Seq("["))

    val result = DownloadOrchestrator.run(client, cfg, testLogger)

    result.isLeft shouldBe true
    result.left.value shouldBe a[DownloadError.InvalidPattern]
  }

  it should "download all subjects without touching the manifest when incremental is disabled" in withTempDir { dir =>
    val client = mock[SchemaRegistryClient]
    val meta   = new SchemaMetadata(1, 9, "AVRO", Collections.emptyList(), """{"type":"long"}""")
    when(client.getLatestSchemaMetadata("svc")).thenReturn(meta)

    val cfg     = config(dir, Seq(RegistrySubject.latest("svc"))).copy(incremental = false)
    val logger  = new RecordingLogger
    val summary = run(client, cfg, registryA, logger)

    summary.succeeded shouldBe 1
    Files.exists(cfg.targetFolder.resolve("svc-9.avsc")) shouldBe true
    Files.exists(cfg.manifestFile) shouldBe false
    logger.infos should contain("svc: incremental disabled")
  }

  // --- The run without a registry address: the hash is checked, registries are not told apart ---

  it should "check the hash in the run without a registry address and record the registry as empty" in withTempDir { dir =>
    val client = registryWith("order-value", 3)
    val cfg    = config(dir, Seq(RegistrySubject("order-value", 3)))

    DownloadOrchestrator.run(client, cfg, testLogger).value.succeeded shouldBe 1

    cacheOf(cfg).entry("", "order-value", 3).value.sha256 shouldBe sha256Of(bodyOf("order-value", 3))
    DownloadOrchestrator.run(client, cfg, testLogger).value.skipped shouldBe 1
  }

  // --- transient and permanent registry failures ---

  /** Fails the first `failures` calls and answers the later ones with `result`. */
  private final class Flaky[A](failures: Int, result: A) {
    private val calls = new AtomicInteger(0)
    def answer(): A   =
      if (calls.getAndIncrement() < failures) throw new IOException("hiccup")
      else result
  }

  private val oneRetry = 1

  /** A run that expands one pinned subject, whose reference read fails `failures` times first. */
  private def runWithFlakyReferences(dir: Path, failures: Int): Either[DownloadError, DownloadSummary] = {
    val client     = registryWith("order-value", 3)
    val references = new Flaky(failures, metadata(3, bodyOf("order-value", 3)))
    when(client.getSchemaMetadata("order-value", 3)).thenAnswer((_: InvocationOnMock) => references.answer())
    val cfg        = config(dir, Seq(RegistrySubject("order-value", 3))).copy(retries = oneRetry, resolveReferences = true)
    DownloadOrchestrator.runForRegistry(client, cfg, registryA, testLogger)
  }

  it should "retry a failed read of references as often as configured" in withTempDir { dir =>
    counts(runWithFlakyReferences(dir, failures = oneRetry).value) shouldBe ((1, 0, 0))
  }

  it should "fail with the subject whose references could not be read once the retries are used up" in withTempDir { dir =>
    runWithFlakyReferences(dir, failures = oneRetry + 1).left.value should matchPattern {
      case DownloadError.SchemaFetchFailed("order-value", _) =>
    }
  }

  /** A run whose subjects come from a pattern, while the subject list fails `failures` times first. */
  private def runWithFlakyList(dir: Path, failures: Int): Either[DownloadError, DownloadSummary] = {
    val client = mock[SchemaRegistryClient]
    val list   = new Flaky[java.util.Collection[String]](failures, List("order-value").asJava)
    when(client.getAllSubjects).thenAnswer((_: InvocationOnMock) => list.answer())
    when(client.getLatestSchemaMetadata("order-value")).thenReturn(metadata(3, bodyOf("order-value", 3)))
    val cfg    = config(dir, Nil).copy(patterns = Seq("order-.*"), retries = oneRetry)
    DownloadOrchestrator.runForRegistry(client, cfg, registryA, testLogger)
  }

  it should "retry a failed subject list as often as configured" in withTempDir { dir =>
    counts(runWithFlakyList(dir, failures = oneRetry).value) shouldBe ((1, 0, 0))
  }

  it should "fail with the list error once the retries are used up" in withTempDir { dir =>
    runWithFlakyList(dir, failures = oneRetry + 1).left.value shouldBe a[DownloadError.SubjectListFailed]
  }

  it should "report a permanent answer to the version check without asking for the schema again" in withTempDir { dir =>
    val client       = registryWith("user-value", 1)
    val unauthorized = new RestClientException("Unauthorized", 401, 401)
    val check        = new AtomicInteger(0)
    when(client.getLatestSchemaMetadata("order-value")).thenAnswer { (_: InvocationOnMock) =>
      check.incrementAndGet()
      throw unauthorized
    }
    val cfg          = config(dir, Seq(RegistrySubject.latest("order-value"), RegistrySubject("user-value", 1)))
    val summary      = run(client, cfg.copy(retries = oneRetry), registryA, testLogger)

    summary.failed shouldBe List(
      RegistrySubject.latest("order-value") -> DownloadError.SchemaFetchFailed("order-value", unauthorized),
    )
    summary.succeeded shouldBe 1
    check.get shouldBe 1
  }

  // --- number of reads ---

  /** A registry with `root` and its two references, which counts every read by version. */
  private def countingRegistry(reads: AtomicInteger): SchemaRegistryClient = {
    val client     = mock[SchemaRegistryClient]
    val references = List("left", "right").map(name => new ConfluentReference(name, name, 1)).asJava
    val none       = Collections.emptyList[ConfluentReference]()
    List("root" -> references, "left" -> none, "right" -> none).foreach { case (name, declared) =>
      when(client.getSchemaMetadata(name, 1)).thenAnswer { (_: InvocationOnMock) =>
        reads.incrementAndGet()
        new SchemaMetadata(1, 1, "AVRO", declared, bodyOf(name, 1))
      }
      when(client.getByVersion(name, 1, false)).thenAnswer { (_: InvocationOnMock) =>
        reads.incrementAndGet()
        schemaEntity(name, 1, bodyOf(name, 1))
      }
    }
    client
  }

  it should "read a schema with two references six times at first and three times when nothing changed" in withTempDir { dir =>
    val reads  = new AtomicInteger(0)
    val client = countingRegistry(reads)
    val cfg    = config(dir, Seq(RegistrySubject("root", 1))).copy(resolveReferences = true, parallelism = 4)

    counts(run(client, cfg, registryA, testLogger)) shouldBe ((3, 0, 0))
    reads.getAndSet(0) shouldBe 6
    counts(run(client, cfg, registryA, testLogger)) shouldBe ((0, 3, 0))
    reads.get shouldBe 3
  }

  "DownloadOrchestrator.runForBuild" should "report the subject when no registry answers" in withTempDir { dir =>
    val cfg     = config(dir, Seq(RegistrySubject("order-value", 1)))
    val auth    = Some(SchemaRegistryAuth.BasicAuth("user", "password"))
    val summary = DownloadOrchestrator.runForBuild("http://127.0.0.1:1", 10, auth, Map.empty, cfg, testLogger).value

    counts(summary) shouldBe ((0, 0, 1))
    val cause = summary.failed.head._2.cause.value
    Iterator.iterate(cause)(_.getCause).takeWhile(_ != null).exists(_.isInstanceOf[ConnectException]) shouldBe true
  }
}

package org.galaxio.avro

import io.confluent.kafka.schemaregistry.avro.AvroSchema
import io.confluent.kafka.schemaregistry.client.rest.entities.{SchemaReference => ConfluentSchemaReference}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import sbt.util.Logger

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.Collections
import scala.jdk.CollectionConverters._
import scala.util.Using

/** How many requests of the download task a real registry has to serve at the same time, seen by a proxy in front of it. Runs go
  * through `DownloadOrchestrator.runForBuild`, the method the sbt task calls.
  */
class ParallelDownloadIntegrationSpec extends AnyFlatSpec with Matchers with SchemaRegistryContainerSuite {

  private val parallelism = 4
  private val leaves      = (1 to 2 * parallelism).map(n => s"it-parallel-leaf-$n").toList
  private val root        = "it-parallel-root"

  private val diamondTop    = "it-diamond-top"
  private val diamondSides  = List("it-diamond-left", "it-diamond-right")
  private val diamondBottom = "it-diamond-bottom"
  private val diamond       = diamondTop :: diamondSides ::: List(diamondBottom)

  private def bodyOf(subject: String): String =
    s"""{"type":"record","name":"${subject.replace('-', '_')}","namespace":"org.galaxio","fields":[{"name":"id","type":"long"}]}"""

  private def register(subject: String, references: List[String]): Unit = {
    val declared = references.map(name => new ConfluentSchemaReference(name, name, 1)).asJava
    registryClient.register(subject, new AvroSchema(bodyOf(subject), declared, Collections.emptyMap[String, String](), null))
    ()
  }

  override protected def registerSubjects(): Unit = {
    leaves.foreach(register(_, Nil))
    register(root, leaves)
    register(diamondBottom, Nil)
    diamondSides.foreach(register(_, List(diamondBottom)))
    register(diamondTop, diamondSides)
  }

  private def withTempDir(test: Path => Any): Unit = {
    val dir = Files.createTempDirectory("parallel-it")
    try test(dir)
    finally Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(Files.deleteIfExists(_))
  }

  private def download(
      url: String,
      dir: Path,
      subjects: List[RegistrySubject],
      resolveReferences: Boolean,
      parallelism: Int = parallelism,
  ): DownloadSummary = {
    val cfg = DownloadConfig(
      subjects = subjects,
      patterns = Nil,
      incremental = true,
      parallelism = parallelism,
      retries = 0,
      resolveReferences = resolveReferences,
      targetFolder = dir.resolve("avro"),
      manifestFile = dir.resolve(".schema-versions.json"),
    )
    DownloadOrchestrator
      .runForBuild(url, Downloader.defaultCacheSize, None, Map.empty, cfg, Logger.Null)
      .fold(error => fail(error.message), identity)
  }

  private def isLeaf(path: String): Boolean = leaves.exists(leaf => path.startsWith(s"/subjects/$leaf/"))

  private def filesOf(dir: Path): Map[String, String] =
    Files
      .list(dir.resolve("avro"))
      .iterator()
      .asScala
      .map(file => file.getFileName.toString -> new String(Files.readAllBytes(file), StandardCharsets.UTF_8))
      .toMap

  "schemaRegistryDownload" should "read as many pinned schemas at the same time as configured, and never more" in withTempDir {
    dir =>
      Using.resource(RegistryProxy.gated(registryUrl, parallelism)(isLeaf)) { proxy =>
        val summary = download(proxy.url, dir, leaves.map(RegistrySubject(_, 1)), resolveReferences = false)
        summary.succeeded shouldBe leaves.size
        proxy.gateFilled shouldBe true
        proxy.peak shouldBe parallelism
      }
  }

  it should "read as many references of one level at the same time as configured, and never more" in withTempDir { dir =>
    Using.resource(RegistryProxy.gated(registryUrl, parallelism)(isLeaf)) { proxy =>
      val summary = download(proxy.url, dir, List(RegistrySubject(root, 1)), resolveReferences = true)
      summary.succeeded shouldBe leaves.size + 1
      proxy.gateFilled shouldBe true
      proxy.peak shouldBe parallelism
    }
  }

  it should "check the latest versions at the same time and ask for each of them once" in withTempDir { dir =>
    Using.resource(RegistryProxy.gated(registryUrl, parallelism)(isLeaf)) { proxy =>
      val summary = download(proxy.url, dir, leaves.map(RegistrySubject.latest), resolveReferences = false)
      summary.succeeded shouldBe leaves.size
      proxy.gateFilled shouldBe true
      proxy.peak shouldBe parallelism
      proxy.requests.sorted shouldBe leaves.map(leaf => s"/subjects/$leaf/versions/latest").sorted
    }
  }

  it should "send one request at a time when parallelism is 1" in withTempDir { dir =>
    Using.resource(RegistryProxy(registryUrl)) { proxy =>
      download(proxy.url, dir, List(RegistrySubject(root, 1)), resolveReferences = true, parallelism = 1)
      proxy.peak shouldBe 1
    }
  }

  it should "write the same files with the same number of requests as a sequential run, and only walk when nothing changed" in withTempDir { dir =>
    val expectedFiles = diamond.map(name => s"$name-1.avsc" -> bodyOf(name)).toMap
    val subjects      = List(RegistrySubject.latest(diamondTop))
    val oncePerSchema = diamond.size
    Using.resource(RegistryProxy(registryUrl)) { proxy =>
      download(proxy.url, dir, subjects, resolveReferences = true) shouldBe DownloadSummary(diamond.size, 0, Nil)
      filesOf(dir) shouldBe expectedFiles
      proxy.requests should have size (2L * oncePerSchema)

      download(proxy.url, dir, subjects, resolveReferences = true) shouldBe DownloadSummary(0, diamond.size, Nil)
      proxy.requests should have size (3L * oncePerSchema)
    }
  }
}

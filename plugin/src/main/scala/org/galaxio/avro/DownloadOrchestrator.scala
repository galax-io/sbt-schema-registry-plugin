package org.galaxio.avro

import io.confluent.kafka.schemaregistry.client.SchemaRegistryClient
import sbt.util.Logger

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scala.util.{Try, Using}

/** Resolved inputs for one `schemaRegistryDownload` run, decoupled from sbt settings so the orchestration can be unit-tested.
  */
final case class DownloadConfig(
    subjects: Seq[RegistrySubject],
    patterns: Seq[String],
    incremental: Boolean,
    parallelism: Int,
    retries: Int,
    resolveReferences: Boolean,
    targetFolder: Path,
    manifestFile: Path,
)

/** Outcome of a download run. `failed` is per-subject and non-fatal here — the caller decides whether to fail the build. */
final case class DownloadSummary(
    succeeded: Int,
    skipped: Int,
    failed: List[(RegistrySubject, DownloadError)],
)

/** Pure-ish core of the download task: pattern resolution → reference expansion → incremental planning → bounded-parallel
  * download → manifest update. The only effects are the injected `client`, manifest file IO and logging, so it is exercisable
  * with a mocked `SchemaRegistryClient` and a temp directory. `Left` is a fatal resolve/expand failure; per-subject download
  * failures are reported in [[DownloadSummary.failed]].
  */
object DownloadOrchestrator {

  /** The client properties of a download run. Confluent's client repeats failed requests by itself once it gets any setting,
    * and its repeats would multiply ours, so they are turned off unless the build sets `max.retries`. A client without settings
    * does not repeat and must stay without them: any setting makes it use a TLS context of its own instead of the JVM's.
    */
  private def withoutClientRetries(auth: Option[SchemaRegistryAuth], properties: Map[String, String]): Map[String, String] =
    if (auth.isEmpty && properties.isEmpty) properties
    else Map("max.retries" -> "0") ++ properties

  /** The whole `schemaRegistryDownload` run: opens the registry connection from the build's settings, downloads and closes it.
    * The task and the integration tests share it, so the tests see the client settings a build gets. The client's own retries
    * are off unless `properties` sets `max.retries`, and a build without auth and properties keeps the JVM's TLS settings.
    */
  private[avro] def runForBuild(
      registryUrl: String,
      cacheSize: Int,
      auth: Option[SchemaRegistryAuth],
      properties: Map[String, String],
      cfg: DownloadConfig,
      logger: Logger,
  ): Either[DownloadError, DownloadSummary] = {
    def connect() = Downloader.buildClient(registryUrl, cacheSize, auth, withoutClientRetries(auth, properties))

    Using.resource(connect()) { primary =>
      Using.resource(RegistryClients.growing(primary)(() => connect())) { clients =>
        runWithClients(clients, cfg, registryUrl, logger, properties)
      }
    }
  }

  /** Download run whose cache entries are keyed by `registryUrl` (credentials stripped), the client settings that pick a
    * registry behind it (`bearer.auth.logical.cluster`), subject and version.
    */
  def runForRegistry(
      client: SchemaRegistryClient,
      cfg: DownloadConfig,
      registryUrl: String,
      logger: Logger,
      properties: Map[String, String] = Map.empty,
  ): Either[DownloadError, DownloadSummary] =
    runWithClients(RegistryClients.single(client), cfg, registryUrl, logger, properties)

  private def runWithClients(
      clients: RegistryClients,
      cfg: DownloadConfig,
      registryUrl: String,
      logger: Logger,
      properties: Map[String, String],
  ): Either[DownloadError, DownloadSummary] =
    validate(cfg) match {
      case Some(err) => Left(err)
      case None      =>
        for {
          resolvedSubjects <- resolveSubjects(clients.primary, cfg, logger)
          expandedSubjects <- expandReferences(clients, cfg, resolvedSubjects, logger)
        } yield download(clients, cfg, CacheManifest.registryOf(registryUrl, properties), expandedSubjects, logger)
    }

  /** Download run that checks the SHA-256 of cached files but does not tell registries apart: entries are keyed by an empty
    * registry address.
    */
  def run(
      client: SchemaRegistryClient,
      cfg: DownloadConfig,
      logger: Logger,
  ): Either[DownloadError, DownloadSummary] =
    runForRegistry(client, cfg, "", logger)

  /** First range violation in the config, if any — shared with the plugin so it can fail fast before opening a registry client.
    * Keeps the orchestrator self-contained for direct callers.
    */
  def validate(cfg: DownloadConfig): Option[DownloadError] =
    if (cfg.parallelism < 1 || cfg.parallelism > ParallelDownloader.MaxParallelism)
      Some(DownloadError.InvalidParallelism(cfg.parallelism))
    else if (cfg.retries < 0 || cfg.retries > ParallelDownloader.MaxRetries)
      Some(DownloadError.InvalidRetryConfig(cfg.retries))
    else None

  private def resolveSubjects(
      client: SchemaRegistryClient,
      cfg: DownloadConfig,
      logger: Logger,
  ): Either[DownloadError, List[RegistrySubject]] =
    if (cfg.patterns.isEmpty) Right(cfg.subjects.toList)
    else {
      val specs =
        cfg.subjects.map(s => SubjectSpec.Exact(s)).toList ++ cfg.patterns.map(p => SubjectSpec.Pattern(p)).toList
      RetryPolicy(cfg.retries).execute(SubjectResolver.resolve(client, specs), "subject list", logger).map { plan =>
        logger.info(s"Resolved ${plan.subjects.size} subject(s) from patterns")
        plan.subjects.toList
      }
    }

  private def expandReferences(
      clients: RegistryClients,
      cfg: DownloadConfig,
      resolved: List[RegistrySubject],
      logger: Logger,
  ): Either[DownloadError, List[RegistrySubject]] =
    if (!cfg.resolveReferences) Right(resolved)
    else {
      val fetch = Downloader.referenceFetch(clients)
      val retry = RetryPolicy(cfg.retries)
      ReferenceResolver
        .resolveByLevel(
          resolved,
          BoundedParallel.traverse(_, cfg.parallelism) { case (subject, version) =>
            retry.execute(fetch(subject, version), subject, logger)
          },
        )
        .map { expanded =>
          val extra = expanded.size - resolved.size
          if (extra > 0) logger.info(s"Resolved $extra referenced schema(s)")
          expanded
        }
    }

  /** The version each `Latest` subject has now: one request per subject, not repeated. A check that fails for a passing reason
    * only costs a download, which has its own retries.
    */
  private def latestVersions(
      clients: RegistryClients,
      subjects: List[RegistrySubject],
      parallelism: Int,
  ): Map[String, Either[DownloadError, Int]] = {
    val names = subjects.collect { case RegistrySubject.Latest(name) => name }.distinct
    BoundedParallel
      .traverse(names, parallelism) { name =>
        name -> Try(clients.latest(name).getVersion: Int).toEither.left.map(DownloadError.SchemaFetchFailed(name, _))
      }
      .toMap
  }

  /** Plans, downloads and records. A version check that ends with a permanent answer is the subject's failure: the schema is
    * not asked for again. The record names what was written, the version the registry returned and the hash of the bytes; a
    * failed download adds nothing and confirms no version.
    */
  private def download(
      clients: RegistryClients,
      cfg: DownloadConfig,
      registry: String,
      expandedSubjects: List[RegistrySubject],
      logger: Logger,
  ): DownloadSummary = {
    val cache = loadCache(cfg.manifestFile, cfg.incremental, logger)

    val checks: Map[String, Either[DownloadError, Int]] =
      if (cfg.incremental) latestVersions(clients, expandedSubjects, cfg.parallelism) else Map.empty

    val refused: Map[String, DownloadError] =
      checks.collect { case (name, Left(error)) if error.cause.exists(RegistryFailure.isPermanent) => name -> error }

    val (rejected, planned) = expandedSubjects.partition {
      case RegistrySubject.Latest(name) => refused.contains(name)
      case _: RegistrySubject.Pinned    => false
    }

    val decisions =
      if (cfg.incremental) CachePlanner.plan(cache, registry, planned, cfg.targetFolder, checks, Sha256.ofFile)
      else planned.map(s => DownloadDecision.Download(s, "incremental disabled"))

    val (skips, downloads) = decisions.partition {
      case _: DownloadDecision.Skip => true
      case _                        => false
    }

    skips.foreach {
      case DownloadDecision.Skip(name, v) => logger.info(s"$name v$v → up to date")
      case _                              => ()
    }

    val downloader         =
      Downloader.withClients(clients, cfg.targetFolder, logger)
    val retryPolicy        = RetryPolicy(maxRetries = cfg.retries)
    val parallelDownloader = ParallelDownloader(downloader, cfg.parallelism, retryPolicy, logger)

    val toDownload = downloads.collect { case d: DownloadDecision.Download => d }
    toDownload.foreach(d => logger.info(s"${d.subject.name}: ${d.reason}"))

    val saveResults = parallelDownloader.saveAll(toDownload.map(_.subject))

    val failures =
      rejected.map(s => s -> refused(s.name)) ++ saveResults.collect { case (s, Left(e)) => s -> e }

    val saved = saveResults.collect { case (_, Right(sv)) =>
      CacheEntry(registry, sv.subject, sv.version, sv.path.getFileName.toString, sv.sha256)
    }

    if (cfg.incremental && saved.nonEmpty) writeCache(cfg.manifestFile, cache.recorded(saved), logger)

    DownloadSummary(saved.size, skips.size, failures)
  }

  private[avro] def loadCache(path: Path, incremental: Boolean, logger: Logger): CacheManifest =
    if (!incremental || !Files.exists(path)) CacheManifest.empty
    else
      Try(new String(Files.readAllBytes(path), StandardCharsets.UTF_8)).toEither
        .flatMap(CacheManifest.fromJson) match {
        case Right(m) => m
        case Left(_)  =>
          logger.warn("Version manifest corrupted, re-downloading all schemas")
          CacheManifest.empty
      }

  private[avro] def writeCache(path: Path, manifest: CacheManifest, logger: Logger): Unit =
    Try {
      Files.createDirectories(path.getParent)
      Files.write(path, manifest.toJson.getBytes(StandardCharsets.UTF_8))
    }.failed.foreach(e => logger.warn(s"Failed to write version manifest: ${e.getMessage}"))
}

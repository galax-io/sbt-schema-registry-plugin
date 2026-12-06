package org.galaxio.avro

import io.confluent.kafka.schemaregistry.client.SchemaRegistryClient
import sbt.util.Logger

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scala.util.Try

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
    validate(cfg) match {
      case Some(err) => Left(err)
      case None      =>
        for {
          resolvedSubjects <- resolveSubjects(client, cfg, logger)
          expandedSubjects <- expandReferences(client, cfg, resolvedSubjects, logger)
        } yield download(client, cfg, CacheManifest.registryOf(registryUrl, properties), expandedSubjects, logger)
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
      SubjectResolver.resolve(client, specs).map { plan =>
        logger.info(s"Resolved ${plan.subjects.size} subject(s) from patterns")
        plan.subjects.toList
      }
    }

  private def expandReferences(
      client: SchemaRegistryClient,
      cfg: DownloadConfig,
      resolved: List[RegistrySubject],
      logger: Logger,
  ): Either[DownloadError, List[RegistrySubject]] =
    if (!cfg.resolveReferences) Right(resolved)
    else
      ReferenceResolver.resolve(resolved, Downloader.referenceFetch(client)).map { expanded =>
        val extra = expanded.size - resolved.size
        if (extra > 0) logger.info(s"Resolved $extra referenced schema(s)")
        expanded
      }

  private def download(
      client: SchemaRegistryClient,
      cfg: DownloadConfig,
      registry: String,
      expandedSubjects: List[RegistrySubject],
      logger: Logger,
  ): DownloadSummary = {
    val cache = loadCache(cfg.manifestFile, cfg.incremental, logger)

    val decisions =
      if (cfg.incremental)
        CachePlanner.plan(
          cache,
          registry,
          expandedSubjects,
          cfg.targetFolder,
          s =>
            Try(client.getLatestSchemaMetadata(s).getVersion: Int).toEither.left
              .map(DownloadError.SchemaFetchFailed(s, _)),
          Sha256.ofFile,
        )
      else
        expandedSubjects.map(s => DownloadDecision.Download(s, "incremental disabled"))

    val (skips, downloads) = decisions.partition {
      case _: DownloadDecision.Skip => true
      case _                        => false
    }

    skips.foreach {
      case DownloadDecision.Skip(name, v) => logger.info(s"$name v$v → up to date")
      case _                              => ()
    }

    val downloader         =
      Downloader.withExternalClient(client, cfg.targetFolder, logger)
    val retryPolicy        = RetryPolicy(maxRetries = cfg.retries)
    val parallelDownloader = ParallelDownloader(downloader, cfg.parallelism, retryPolicy, logger)

    val toDownload = downloads.collect { case d: DownloadDecision.Download => d }
    toDownload.foreach(d => logger.info(s"${d.subject.name}: ${d.reason}"))

    val saveResults = parallelDownloader.saveAll(toDownload.map(_.subject))

    val failures = saveResults.collect { case (s, Left(e)) => s -> e }

    // The record names what was written: the version the registry returned and the hash of the bytes.
    // Failed downloads add nothing; they confirm no version.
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

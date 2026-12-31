package org.galaxio.schemaregistry

import org.galaxio.schemaregistry.confluent.{ClientSettings, ConfluentRegistry}

import java.nio.file.Path
import scala.concurrent.duration.*
import scala.util.Using

/** What a build asks to download, where to and how. */
final case class DownloadConfig(
    urls: Seq[String],
    subjects: Seq[RegistrySubject],
    targetFolder: Path,
    cleanup: Boolean,
    timeout: FiniteDuration,
    auth: Option[SchemaRegistryAuth],
    properties: Map[String, String],
    parallelism: Int,
    retries: Int,
) {

  override def toString: String = {
    val addresses = urls.map(ClientSettings.masked)
    val shown     = ClientSettings.shown(properties)
    s"DownloadConfig($addresses,$subjects,$targetFolder,$cleanup,$timeout,$auth,$shown,$parallelism,$retries)"
  }
}

/** Where the schemas of the tests come from, given what the main sources ask for. */
enum Beside {
  case Own
  case Main
}

/** Downloads from the registry behind the addresses of a configuration. Every setting is checked before the first request. */
object Download {

  private val Cluster = "bearer.auth.logical.cluster"

  def run(config: DownloadConfig): Either[SyncError, SyncReport] =
    for {
      _        <- checked(config).left.map(SyncError(_))
      settings <- ClientSettings.from(config.urls, config.auth, config.properties, config.timeout).left.map(SyncError(_))
      registry <- opened(config, settings)
      report   <- Using.resource(registry)(
                    Sync(
                      config.subjects,
                      config.targetFolder,
                      config.cleanup,
                      config.parallelism,
                      identity(settings.urls, settings.configs),
                      _,
                    ),
                  )
    } yield report

  /** Where the tests download: the folder of the project, or their own while the project keeps the usual one. */
  def testsFolder(project: Path, usual: Path, own: Path): Path =
    if (place(project) == place(usual)) own else project

  /** Whether the tests download on their own or take what the main sources download, when both may name one folder. */
  def beside(main: DownloadConfig, tests: DownloadConfig): Either[SyncError, Beside] =
    if (spelledAlike(main.targetFolder) != spelledAlike(tests.targetFolder)) Right(Beside.Own)
    else if (place(main.targetFolder) != place(tests.targetFolder))
      Left(
        SyncError(
          s"${main.targetFolder} of Compile and ${tests.targetFolder} of Test differ only in the case or the form of a " +
            "letter, which some systems take for one folder: spell them the same, or set Test / schemaRegistryTargetFolder " +
            "to another one",
        ),
      )
    else
      Either.cond(
        asked(main) == asked(tests),
        Beside.Main,
        SyncError(
          s"${tests.targetFolder} is the folder of Compile and of Test, whose settings differ: " +
            "set Test / schemaRegistryTargetFolder",
        ),
      )

  private def asked(config: DownloadConfig): DownloadConfig =
    config.copy(
      urls = config.urls.sorted,
      subjects = config.subjects.sortBy(_.toString),
      targetFolder = place(config.targetFolder),
    )

  private def place(folder: Path): Path = folder.toAbsolutePath.normalize

  private def spelledAlike(folder: Path): String = SchemaFiles.folded(place(folder).toString)

  /** The registry a manifest belongs to: its addresses in any order, without logins, and the logical cluster when named. */
  private[schemaregistry] def identity(urls: Seq[String], properties: Map[String, String]): String =
    (urls.map(url => ClientSettings.withoutLogin(url).stripSuffix("/")).sorted ++ cluster(properties)).mkString(",")

  private def cluster(properties: Map[String, String]): Option[String] =
    properties.get(s"schema.registry.$Cluster").orElse(properties.get(Cluster))

  private def checked(config: DownloadConfig): Either[String, Unit] =
    for {
      _ <- parallel(config.parallelism)
      _ <- connection(config.urls, config.retries, config.timeout, needsAddress = config.subjects.nonEmpty)
      _ <- config.subjects.map(RegistrySubject.validate).collectFirst { case Left(reason) => reason }.toLeft(())
      _ <- Either.cond(!cluster(config.properties).exists(_.exists(_.isControl)), (), s"$Cluster has a control character")
    } yield ()

  /** How many requests may be made at once. */
  private[schemaregistry] def parallel(parallelism: Int): Either[String, Unit] =
    Either.cond(
      parallelism >= 1 && parallelism <= 32,
      (),
      s"schemaRegistryParallelism must be from 1 to 32, not $parallelism",
    )

  /** The settings every request to the registry depends on. */
  private[schemaregistry] def connection(
      urls: Seq[String],
      retries: Int,
      timeout: FiniteDuration,
      needsAddress: Boolean,
  ): Either[String, Unit] = {
    val longest = Int.MaxValue.millis
    for {
      _ <- Either.cond(retries >= 0 && retries <= 10, (), s"schemaRegistryRetries must be from 0 to 10, not $retries")
      _ <- Either.cond(
             timeout > Duration.Zero && timeout <= longest,
             (),
             s"schemaRegistryTimeout must be more than 0 and at most $longest, not $timeout",
           )
      _ <- Either.cond(urls.nonEmpty || !needsAddress, (), "schemaRegistryUrls is empty")
      _ <- Either.cond(!urls.exists(_.exists(_.isControl)), (), "schemaRegistryUrls has an address with a control character")
    } yield ()
  }

  private def opened(config: DownloadConfig, settings: ClientSettings): Either[SyncError, Registry] =
    if (settings.urls.isEmpty) Right(Unaddressed)
    else
      ConfluentRegistry
        .opened(settings)
        .map(RetryingRegistry(_, config.retries, config.timeout, Timer.system))
        .left
        .map(SyncError(_))

  private[schemaregistry] object Unaddressed extends Registry {
    private val none = Left(RegistryError.Permanent("schemaRegistryUrls is empty"))

    def version(subject: String, version: Int): Either[RegistryError, Schema] = none
    def latest(subject: String): Either[RegistryError, Schema]                = none
    def subjects(): Either[RegistryError, Seq[String]]                        = none
    def close(): Unit                                                         = ()
  }
}

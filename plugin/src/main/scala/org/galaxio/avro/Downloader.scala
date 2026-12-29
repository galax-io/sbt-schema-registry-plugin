package org.galaxio.avro

import io.confluent.kafka.schemaregistry.client.{CachedSchemaRegistryClient, SchemaRegistryClient}
import sbt.util.Logger

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.{HashMap => JHashMap}
import scala.jdk.CollectionConverters._
import scala.util.Try

final class Downloader private[avro] (
    clients: RegistryClients,
    schemaOutputDir: Path,
    logger: Logger,
    closeAction: () => Unit = () => (),
) extends AutoCloseable {

  private[avro] def this(client: SchemaRegistryClient, schemaOutputDir: Path, logger: Logger) =
    this(RegistryClients.single(client), schemaOutputDir, logger)

  override def close(): Unit =
    Try(closeAction()).failed.foreach(e => logger.warn(s"Failed to close schema registry client: ${e.getMessage}"))

  private[avro] def saveSchema(subject: RegistrySubject): Either[DownloadError, SavedSchema] =
    for {
      _                  <- validateSubjectName(subject.name)
      resolved           <- fetchSchema(subject)
      (version, body, st) = resolved
      saved              <- writeSchema(subject.name, version, body, st)
    } yield saved

  def schemaSubjectToFile(subject: RegistrySubject): Either[DownloadError, Path] =
    saveSchema(subject).map(_.path)

  private def validateSubjectName(name: String): Either[DownloadError, Unit] =
    if (name.contains('/') || name.contains('\\')) Left(DownloadError.InvalidSubjectName(name))
    else Right(())

  private def fetchSchema(subject: RegistrySubject): Either[DownloadError, (Int, String, SchemaType)] = {
    logger.info(s"Downloading schema ${subject.name} version=${versionLabel(subject)}")
    for {
      raw <- Try {
               subject match {
                 case RegistrySubject.Pinned(name, version) =>
                   val s = clients.pinned(_.getByVersion(name, version, false))
                   (s.getVersion: Int, s.getSchema, s.getSchemaType)
                 case RegistrySubject.Latest(name)          =>
                   val meta = clients.latest(name)
                   (meta.getVersion: Int, meta.getSchema, meta.getSchemaType)
               }
             }.toEither.left.map(DownloadError.SchemaFetchFailed(subject.name, _))
      st  <- SchemaType
               .fromRegistryLabel(raw._3)
               .left
               .map(_ => DownloadError.UnsupportedSchemaType(Option(raw._3).getOrElse(""), subject.name))
    } yield (raw._1, raw._2, st)
  }

  private def writeSchema(
      subjectName: String,
      version: Int,
      body: String,
      schemaType: SchemaType,
  ): Either[DownloadError, SavedSchema] =
    Try {
      if (Files.notExists(schemaOutputDir)) Files.createDirectories(schemaOutputDir)
      val fileName = s"$subjectName-$version.${schemaType.extension}"
      val bytes    = body.getBytes(StandardCharsets.UTF_8)
      val path     = Files.write(schemaOutputDir.resolve(fileName), bytes)
      logger.info(s"Saved schema $subjectName to $path")
      SavedSchema(subjectName, version, path, Sha256.ofBytes(bytes))
    }.toEither.left.map(DownloadError.WriteError(schemaOutputDir, _))

  private def versionLabel(subject: RegistrySubject): String = subject match {
    case RegistrySubject.Pinned(_, v) => v.toString
    case _: RegistrySubject.Latest    => "latest"
  }
}

/** A schema file written by `Downloader.saveSchema`: `version` is the one the registry returned, `sha256` the SHA-256 of the
  * bytes written.
  */
private[avro] final case class SavedSchema(subject: String, version: Int, path: Path, sha256: String)

object Downloader {
  val defaultCacheSize = 200

  /** Build the `fetch` function [[ReferenceResolver]] needs, backed by a registry client.
    *
    * Reads a schema's metadata (`getSchemaMetadata` for a pinned version, `getLatestSchemaMetadata` for latest) and maps its
    * references to the domain [[SchemaReference]]. Confluent's `getReferences` may be null and its `getVersion` is a boxed
    * `Integer`, both handled here. Shared by the download task and integration tests so they exercise the same mapping.
    */
  private[avro] def referenceFetch(
      client: SchemaRegistryClient,
  ): (String, Option[Int]) => Either[DownloadError, ResolvedSchema] =
    referenceFetch(RegistryClients.single(client))

  private[avro] def referenceFetch(
      clients: RegistryClients,
  ): (String, Option[Int]) => Either[DownloadError, ResolvedSchema] =
    (subject, version) =>
      Try {
        val meta = version match {
          case Some(v) => clients.pinned(_.getSchemaMetadata(subject, v))
          case None    => clients.latest(subject)
        }
        val refs = Option(meta.getReferences)
          .map(_.asScala.toList)
          .getOrElse(Nil)
          .map(r => SchemaReference(r.getName, r.getSubject, r.getVersion.intValue))
        ResolvedSchema(subject, meta.getVersion: Int, refs)
      }.toEither.left.map(DownloadError.SchemaFetchFailed(subject, _))

  private[avro] def buildConfig(
      auth: Option[SchemaRegistryAuth],
      properties: Map[String, String],
  ): Map[String, Any] = {
    val authEntries = auth.fold(Map.empty[String, Any]) { case SchemaRegistryAuth.BasicAuth(user, pass) =>
      Map[String, Any](
        "basic.auth.credentials.source" -> "USER_INFO",
        "basic.auth.user.info"          -> s"$user:$pass",
      )
    }
    properties ++ authEntries
  }

  /** The settings with the check of the host name in the registry's certificate. A client that has settings accepts any name
    * unless they name the algorithm, so it is named here; the value of the build, `none` and an empty one included, is kept.
    * Empty settings stay empty, and such a client takes the TLS settings of the JVM.
    */
  private[avro] def withHostNameCheck(config: Map[String, Any]): Map[String, Any] =
    if (config.isEmpty) config
    else Map[String, Any]("schema.registry.ssl.endpoint.identification.algorithm" -> "https") ++ config

  /** The registry addresses in a comma-separated setting, without the spaces around them and without empty parts. */
  private[avro] def addressesOf(registryUrl: String): List[String] =
    registryUrl.split(',').map(_.trim).filter(_.nonEmpty).toList

  /** A client for one address or a comma-separated list, which the client tries in turn when an address does not answer.
    *
    * Without settings the client is built from text, not from a list and an empty configuration: only a client that got a
    * configuration repeats failed requests by itself, and tasks without settings have never had that.
    */
  private[avro] def buildClient(
      rootUrl: String,
      cacheSize: Int = defaultCacheSize,
      auth: Option[SchemaRegistryAuth] = None,
      properties: Map[String, String] = Map.empty,
  ): CachedSchemaRegistryClient = {
    val addresses = addressesOf(rootUrl)
    val config    = withHostNameCheck(buildConfig(auth, properties))
    if (config.isEmpty) new CachedSchemaRegistryClient(addresses.mkString(","), cacheSize)
    else new CachedSchemaRegistryClient(addresses.asJava, cacheSize, new JHashMap[String, Any](config.asJava))
  }

  private[avro] def withExternalClient(
      client: SchemaRegistryClient,
      schemaOutputDir: Path,
      logger: Logger,
  ): Downloader =
    new Downloader(client, schemaOutputDir, logger)

  private[avro] def withClients(clients: RegistryClients, schemaOutputDir: Path, logger: Logger): Downloader =
    new Downloader(clients, schemaOutputDir, logger)

  def apply(
      rootUrl: String,
      schemaOutputDir: Path,
      logger: Logger,
      cacheSize: Int = defaultCacheSize,
      auth: Option[SchemaRegistryAuth] = None,
      properties: Map[String, String] = Map.empty,
  ): Downloader = {
    val client = buildClient(rootUrl, cacheSize, auth, properties)
    new Downloader(RegistryClients.single(client), schemaOutputDir, logger, () => client.close())
  }
}

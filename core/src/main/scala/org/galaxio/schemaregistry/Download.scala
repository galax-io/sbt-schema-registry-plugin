package org.galaxio.schemaregistry

import org.galaxio.schemaregistry.confluent.ConfluentRegistry

import java.nio.file.Path
import scala.util.Using

/** What a build asks to download and where to. */
final case class DownloadConfig(urls: Seq[String], subjects: Seq[RegistrySubject], targetFolder: Path, cleanup: Boolean)

/** Downloads from the registry behind the addresses of a configuration. */
object Download {
  def run(config: DownloadConfig): Either[SyncError, SyncReport] = {
    val identity = config.urls.map(_.stripSuffix("/")).sorted.mkString(",")
    Using.resource(ConfluentRegistry(config.urls))(Sync(config.subjects, config.targetFolder, config.cleanup, identity, _))
  }
}

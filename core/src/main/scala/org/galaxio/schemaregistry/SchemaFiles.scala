package org.galaxio.schemaregistry

import java.nio.file.{Files, LinkOption, Path}
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import scala.jdk.CollectionConverters.*
import scala.util.{Try, Using}

/** The folder of the plugin on disk: what may be written there and what was. */
private object SchemaFiles {

  /** Refuses a name that would not name a file directly in the folder, as one with a drive or a stream would on Windows. */
  def inside(folder: Path, names: Seq[String]): Either[SyncError, Unit] =
    names
      .find(name => !liesIn(folder, name))
      .map(name => SyncError(s"$name does not name a file of the folder $folder"))
      .toLeft(())

  /** Whether the name is, as it is written, the name of a file directly in the folder. */
  def liesIn(folder: Path, name: String): Boolean =
    Try {
      val base = folder.toAbsolutePath.normalize
      val file = base.resolve(name).normalize
      file.getParent == base && file.getFileName.toString == name
    }.getOrElse(false)

  /** Refuses names that some file systems would take for one file, between themselves or with a file of the folder. */
  def distinct(folder: Path, names: Seq[String]): Either[SyncError, Unit] = {
    val alike = (names ++ present(folder)).distinct.groupBy(folded)
    names
      .flatMap(name => alike.get(folded(name)))
      .find(_.sizeIs > 1)
      .map(same => SyncError(s"these names would be one file on some systems: ${same.sorted.mkString(", ")}"))
      .toLeft(())
  }

  /** Refuses a symbolic link or a directory where a schema file belongs: writing there could leave the folder. */
  def plain(folder: Path, needed: Seq[Needed]): Either[SyncError, Unit] =
    needed.find { schema =>
      val file = folder.resolve(schema.fileName)
      Files.isSymbolicLink(file) || Files.isDirectory(file)
    }
      .map(schema => SyncError(s"${schema.fileName} is a link or a directory, not a file, so nothing is written"))
      .toLeft(())

  /** Refuses to write over a file the plugin did not write, unless it already holds the schema. */
  def free(folder: Path, needed: Seq[Needed], owned: Set[String]): Either[SyncError, Unit] =
    needed.find { schema =>
      val file = folder.resolve(schema.fileName)
      !owned(schema.fileName) && Files.exists(file) && sha256(Files.readAllBytes(file)) != schema.sha256
    }
      .map(schema =>
        SyncError(s"${schema.fileName} holds something else and the plugin did not write it, so nothing is written"),
      )
      .toLeft(())

  /** Writes the schemas that were read, records every file of the plugin and returns the files of the needed schemas. */
  def write(
      folder: Path,
      identity: String,
      needed: Seq[Needed],
      previous: Seq[ManifestEntry],
      cleanup: Boolean,
  ): (Seq[Path], Seq[String]) = {
    Files.createDirectories(folder)
    val owned   = previous.filter(_.owned).map(_.file).toSet
    val foreign =
      needed.filter(schema => !owned(schema.fileName) && Files.exists(folder.resolve(schema.fileName))).map(_.fileName).toSet
    needed
      .filterNot(schema => foreign(schema.fileName))
      .filterNot(schema => holds(folder.resolve(schema.fileName), schema.sha256))
      .foreach(schema => schema.body.foreach(AtomicFile.write(folder.resolve(schema.fileName), _)))

    val names           = needed.map(_.fileName).toSet
    val unused          = previous.filterNot(entry => names(entry.file))
    val (removed, kept) = unused.partition(entry => cleanup && entry.owned && unchanged(folder, entry))
    removed.foreach(entry => Files.delete(folder.resolve(entry.file)))
    val changed         = kept.filter(entry => cleanup && entry.owned && Files.exists(folder.resolve(entry.file)))

    Manifest.write(
      folder,
      needed.map { schema =>
        ManifestEntry(
          identity,
          schema.fileName,
          schema.key.subject,
          schema.key.version,
          schema.kind,
          schema.sha256,
          owned = !foreign(schema.fileName),
          schema.references,
        )
      } ++ kept,
    )
    (
      needed.map(schema => folder.resolve(schema.fileName)),
      changed.map(entry => s"${entry.file} is no longer needed but was changed by hand, so it is not removed"),
    )
  }

  def unchanged(folder: Path, entry: ManifestEntry): Boolean = holds(folder.resolve(entry.file), entry.sha256)

  private def holds(file: Path, sha: String): Boolean =
    Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && sha256(Files.readAllBytes(file)) == sha

  def sha256(content: Array[Byte]): String =
    MessageDigest.getInstance("SHA-256").digest(content).map(byte => f"$byte%02x").mkString

  private def present(folder: Path): Seq[String] =
    if (Files.isDirectory(folder))
      Using.resource(Files.list(folder))(_.iterator().asScala.map(_.getFileName.toString).toList)
    else Seq.empty

  /** A name as a file system that ignores case and the form of a letter would read it. */
  def folded(name: String): String = Normalizer.normalize(name, Normalizer.Form.NFC).toLowerCase(Locale.ROOT)
}

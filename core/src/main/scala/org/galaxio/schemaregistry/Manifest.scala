package org.galaxio.schemaregistry

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import scala.util.Try

/** What the plugin remembers about one file of its folder. */
final case class ManifestEntry(
    registry: String,
    file: String,
    subject: String,
    version: Int,
    kind: SchemaKind,
    sha256: String,
    owned: Boolean,
    references: Seq[SubjectVersion],
)

/** The entries of a manifest, and why they could not be read when they could not. */
final case class ManifestContent(entries: Seq[ManifestEntry], warnings: Seq[String])

/** The file in the plugin's folder that says which files the plugin wrote and what each holds. */
object Manifest {
  val FileName: String = ".schema-registry"

  private val Header = "schema-registry\t1"

  def read(folder: Path): ManifestContent = {
    val path = folder.resolve(FileName)
    if (!Files.exists(path)) ManifestContent(Seq.empty, Seq.empty)
    else
      Try(Files.readString(path, UTF_8)).toOption.flatMap(parse) match {
        case Some(entries) =>
          val (own, others) = entries.partition(namesItsSchema(folder, _))
          ManifestContent(
            own,
            others.map(entry => s"$path names ${entry.file}, which is not the file of its schema, so it is ignored"),
          )
        case None          => ManifestContent(Seq.empty, Seq(s"$path cannot be read, so nothing in it is used"))
      }
  }

  def write(folder: Path, entries: Seq[ManifestEntry]): Unit =
    AtomicFile.write(folder.resolve(FileName), (Header +: entries.map(render)).mkString("", "\n", "\n"))

  private def namesItsSchema(folder: Path, entry: ManifestEntry): Boolean =
    RegistrySubject
      .validName(entry.subject)
      .isRight && entry.file == SchemaFileName(SubjectVersion(entry.subject, entry.version), entry.kind) &&
      SchemaFiles.liesIn(folder, entry.file)

  private def render(entry: ManifestEntry): String = {
    val references = entry.references.flatMap(reference => Seq(reference.subject, reference.version.toString))
    val fields     = Seq(
      "file",
      entry.registry,
      entry.file,
      entry.subject,
      entry.version.toString,
      entry.kind.extension,
      entry.sha256,
      entry.owned.toString,
    )
    (fields ++ references).mkString("\t")
  }

  private def parse(text: String): Option[Seq[ManifestEntry]] =
    text.linesIterator.toList match {
      case Header :: lines => all(lines.map(parseEntry))
      case _               => None
    }

  private def parseEntry(line: String): Option[ManifestEntry] =
    line.split("\t", -1).toList match {
      case "file" :: registry :: file :: subject :: version :: extension :: sha256 :: owned :: references =>
        for {
          number <- version.toIntOption
          kind   <- SchemaKind.values.find(_.extension == extension)
          own    <- owned.toBooleanOption
          refs   <- all(references.grouped(2).map(parseReference).toList)
        } yield ManifestEntry(registry, file, subject, number, kind, sha256, own, refs)
      case _                                                                                              => None
    }

  private def parseReference(fields: List[String]): Option[SubjectVersion] =
    fields match {
      case List(subject, version) => version.toIntOption.map(SubjectVersion(subject, _))
      case _                      => None
    }

  private def all[A](parsed: List[Option[A]]): Option[List[A]] = {
    val present = parsed.flatten
    Option.when(present.sizeCompare(parsed) == 0)(present)
  }
}

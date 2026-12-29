package org.galaxio.schemaregistry

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.security.MessageDigest
import java.util.regex.Pattern

/** Why a download did not happen. The message holds no secret. */
final case class SyncError(message: String)

/** What a download found and did. */
final case class SyncReport(files: Seq[Path], warnings: Seq[String])

/** A schema a build needs: read from the registry when it has a body, already in the folder when it has none. */
private final case class Needed(
    key: SubjectVersion,
    kind: SchemaKind,
    references: Seq[SubjectVersion],
    sha256: String,
    body: Option[String],
) {
  def fileName: String = s"${key.subject}-${key.version}.${kind.extension}"
}

/** Brings the schemas a build asks for, with everything they refer to, into a folder. */
object Sync {

  def apply(
      subjects: Seq[RegistrySubject],
      folder: Path,
      identity: String,
      registry: Registry,
  ): Either[SyncError, SyncReport] = {
    val named  = subjects.collect { case RegistrySubject.Latest(name) => name }
    val pinned = subjects.collect { case RegistrySubject.Pinned(name, version) => SubjectVersion(name, version) }
    val cache  = Manifest
      .read(folder)
      .entries
      .filter(entry => entry.registry == identity && unchanged(folder, entry))
      .map(entry => SubjectVersion(entry.subject, entry.version) -> entry)
      .toMap
    for {
      listed <- registryNames(subjects, registry)
      newest <- readAll((named ++ matched(subjects, listed)).distinct, name => registry.latest(name).map(fetched))
      others <- resolve(pinned ++ newest.flatMap(_.references), newest.map(_.key).toSet) { key =>
                  cache.get(key).fold(registry.version(key.subject, key.version).map(fetched))(entry => Right(cached(entry)))
                }
    } yield SyncReport(write(folder, identity, (newest ++ others).sortBy(_.fileName)), warnings(subjects, listed))
  }

  private def fetched(schema: Schema): Needed =
    Needed(schema.key, schema.kind, schema.references, sha256(schema.body.getBytes(UTF_8)), Some(schema.body))

  private def cached(entry: ManifestEntry): Needed =
    Needed(SubjectVersion(entry.subject, entry.version), entry.kind, entry.references, entry.sha256, None)

  private def unchanged(folder: Path, entry: ManifestEntry): Boolean = {
    val file = folder.resolve(entry.file)
    Files.isRegularFile(file) && sha256(Files.readAllBytes(file)) == entry.sha256
  }

  private def sha256(content: Array[Byte]): String =
    MessageDigest.getInstance("SHA-256").digest(content).map(byte => f"$byte%02x").mkString

  private def patterns(subjects: Seq[RegistrySubject]): Seq[Pattern] =
    subjects.collect { case RegistrySubject.Matching(regex) => Pattern.compile(regex) }

  private def registryNames(subjects: Seq[RegistrySubject], registry: Registry): Either[SyncError, Seq[String]] =
    if (patterns(subjects).isEmpty) Right(Seq.empty)
    else registry.subjects().left.map(error => SyncError(error.message))

  private def matched(subjects: Seq[RegistrySubject], listed: Seq[String]): Seq[String] = {
    val wanted   = patterns(subjects)
    val explicit = subjects.collect {
      case RegistrySubject.Pinned(name, _) => name
      case RegistrySubject.Latest(name)    => name
    }.toSet
    listed.filter(name => wanted.exists(_.matcher(name).matches())).filterNot(explicit)
  }

  private def warnings(subjects: Seq[RegistrySubject], listed: Seq[String]): Seq[String] =
    if (subjects.isEmpty) Seq("the list of subjects is empty, so nothing is downloaded")
    else
      patterns(subjects)
        .filterNot(pattern => listed.exists(pattern.matcher(_).matches()))
        .map(pattern => s"no subject matches ${pattern.pattern}")

  private def write(folder: Path, identity: String, needed: Seq[Needed]): Seq[Path] = {
    Files.createDirectories(folder)
    needed.foreach(schema => schema.body.foreach(AtomicFile.write(folder.resolve(schema.fileName), _)))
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
          owned = true,
          schema.references,
        )
      },
    )
    needed.map(schema => folder.resolve(schema.fileName))
  }

  private def resolve(wanted: Seq[SubjectVersion], seen: Set[SubjectVersion])(
      read: SubjectVersion => Either[RegistryError, Needed],
  ): Either[SyncError, Seq[Needed]] = {
    val next = wanted.distinct.filterNot(seen)
    if (next.isEmpty) Right(Seq.empty)
    else
      for {
        level <- readAll(next, read)
        rest  <- resolve(level.flatMap(_.references), seen ++ next)(read)
      } yield level ++ rest
  }

  private def readAll[A](keys: Seq[A], read: A => Either[RegistryError, Needed]): Either[SyncError, Seq[Needed]] =
    keys.foldLeft[Either[SyncError, Seq[Needed]]](Right(Seq.empty)) { (done, key) =>
      done.flatMap(needed => read(key).left.map(error => SyncError(error.message)).map(needed :+ _))
    }
}

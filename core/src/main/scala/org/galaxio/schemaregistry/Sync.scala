package org.galaxio.schemaregistry

import java.io.{IOException, UncheckedIOException}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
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
      cleanup: Boolean,
      parallelism: Int,
      identity: String,
      registry: Registry,
  ): Either[SyncError, SyncReport] =
    try brought(subjects, folder, cleanup, parallelism, identity, registry)
    catch {
      case failed @ (_: IOException | _: UncheckedIOException) =>
        Left(SyncError(s"the folder $folder cannot be used: $failed"))
    }

  private def brought(
      subjects: Seq[RegistrySubject],
      folder: Path,
      cleanup: Boolean,
      parallelism: Int,
      identity: String,
      registry: Registry,
  ): Either[SyncError, SyncReport] = {
    val named    = subjects.collect { case RegistrySubject.Latest(name) => name }
    val pinned   = subjects.collect { case RegistrySubject.Pinned(name, version) => SubjectVersion(name, version) }
    val recorded = Manifest.read(folder)
    val entries  = recorded.entries
    val owned    = entries.filter(_.owned).map(_.file).toSet
    val cache    = entries
      .filter(entry => entry.registry == identity && SchemaFiles.unchanged(folder, entry))
      .map(entry => SubjectVersion(entry.subject, entry.version) -> entry)
      .toMap
    for {
      listed <- registryNames(subjects, registry)
      names   = (named ++ matched(subjects, listed)).distinct
      _      <- usable(names ++ pinned.map(_.subject))
      newest <- readAll(names, parallelism) { name =>
                  registry.latest(name).map(answer => fetched(SubjectVersion(name, answer.version), answer))
                }
      others <-
        resolve(pinned ++ newest.flatMap(_.references), newest.map(_.key).toSet, parallelism) { key =>
          cache.get(key).fold(registry.version(key.subject, key.version).map(fetched(key, _)))(entry => Right(cached(entry)))
        }
      needed  = (newest ++ others).sortBy(_.fileName)
      _      <- SchemaFiles.inside(folder, needed.map(_.fileName))
      _      <- SchemaFiles.distinct(folder, needed.map(_.fileName))
      _      <- SchemaFiles.plain(folder, needed)
      _      <- SchemaFiles.free(folder, needed, owned)
      written = SchemaFiles.write(folder, identity, needed, entries, cleanup)
    } yield SyncReport(written._1, warnings(subjects, listed) ++ recorded.warnings ++ written._2)
  }

  private def usable(names: Seq[String]): Either[SyncError, Unit] =
    names.map(RegistrySubject.validName).collectFirst { case Left(reason) => SyncError(reason) }.toLeft(())

  /** A schema under the name it was asked for: a name that an answer holds never names a file. */
  private def fetched(key: SubjectVersion, schema: Schema): Needed =
    Needed(key, schema.kind, schema.references, SchemaFiles.sha256(schema.body.getBytes(UTF_8)), Some(schema.body))

  private def cached(entry: ManifestEntry): Needed =
    Needed(SubjectVersion(entry.subject, entry.version), entry.kind, entry.references, entry.sha256, None)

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

  private def resolve(wanted: Seq[SubjectVersion], seen: Set[SubjectVersion], parallelism: Int)(
      read: SubjectVersion => Either[RegistryError, Needed],
  ): Either[SyncError, Seq[Needed]] = {
    val next = wanted.distinct.filterNot(seen)
    if (next.isEmpty) Right(Seq.empty)
    else
      for {
        _     <- usable(next.map(_.subject))
        level <- readAll(next, parallelism)(read)
        rest  <- resolve(level.flatMap(_.references), seen ++ next, parallelism)(read)
      } yield level ++ rest
  }

  private def readAll[A](keys: Seq[A], parallelism: Int)(
      read: A => Either[RegistryError, Needed],
  ): Either[SyncError, Seq[Needed]] =
    Parallel.traverse(keys, parallelism)(read).left.map(error => SyncError(error.message))
}

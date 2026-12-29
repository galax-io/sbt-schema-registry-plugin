package org.galaxio.schemaregistry

import java.nio.file.{Files, Path}
import java.util.regex.Pattern

/** Why a download did not happen. The message holds no secret. */
final case class SyncError(message: String)

/** What a download found and did. */
final case class SyncReport(files: Seq[Path], warnings: Seq[String])

/** Brings the schemas a build asks for, with everything they refer to, into a folder. */
object Sync {

  def apply(
      subjects: Seq[RegistrySubject],
      folder: Path,
      registry: Registry,
  ): Either[SyncError, SyncReport] = {
    val named  = subjects.collect { case RegistrySubject.Latest(name) => name }
    val pinned = subjects.collect { case RegistrySubject.Pinned(name, version) => SubjectVersion(name, version) }
    for {
      listed <- registryNames(subjects, registry)
      newest <- readAll((named ++ matched(subjects, listed)).distinct, registry.latest)
      others <- resolve(pinned ++ newest.flatMap(_.references), registry, newest.map(_.key).toSet)
    } yield SyncReport(write(folder, (newest ++ others).sortBy(_.fileName)), warnings(subjects, listed))
  }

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

  private def write(folder: Path, schemas: Seq[Schema]): Seq[Path] = {
    Files.createDirectories(folder)
    schemas.map { schema =>
      val file = folder.resolve(schema.fileName)
      AtomicFile.write(file, schema.body)
      file
    }
  }

  private def resolve(
      wanted: Seq[SubjectVersion],
      registry: Registry,
      seen: Set[SubjectVersion],
  ): Either[SyncError, Seq[Schema]] = {
    val next = wanted.distinct.filterNot(seen)
    if (next.isEmpty) Right(Seq.empty)
    else
      for {
        level <- readAll(next, key => registry.version(key.subject, key.version))
        rest  <- resolve(level.flatMap(_.references), registry, seen ++ next)
      } yield level ++ rest
  }

  private def readAll[A](keys: Seq[A], read: A => Either[RegistryError, Schema]): Either[SyncError, Seq[Schema]] =
    keys.foldLeft[Either[SyncError, Seq[Schema]]](Right(Seq.empty)) { (done, key) =>
      done.flatMap(schemas => read(key).left.map(error => SyncError(error.message)).map(schemas :+ _))
    }
}

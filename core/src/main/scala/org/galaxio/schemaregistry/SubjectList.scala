package org.galaxio.schemaregistry

import java.util.Locale
import scala.util.Using

/** A subject of the registry with its versions and the level set for it, or why the level could not be read. */
final case class ListedSubject(name: String, versions: Seq[Int], level: Either[String, Option[String]])

/** The subjects that were asked for, in the order of their names. */
final case class Listing(subjects: Seq[ListedSubject]) {

  def lines: Seq[String] = {
    val width = subjects.map(_.name.length).maxOption.getOrElse(0)
    s"Found ${subjects.size} subject(s):" +: subjects.map { subject =>
      s"  ${subject.name.padTo(width, ' ')}  (versions: ${range(subject.versions)}, compat: ${shown(subject.level)})"
    }
  }

  def warnings: Seq[String] =
    subjects.flatMap(_.level.left.toOption) match {
      case Seq()                  => Seq.empty
      case reasons @ (first +: _) => Seq(s"the compatibility level of ${reasons.size} subject(s) could not be read: $first")
    }

  private def range(versions: Seq[Int]): String =
    versions.sorted match {
      case Seq()                => "none"
      case Seq(only)            => only.toString
      case first +: (_ :+ last) => s"$first..$last"
    }

  private def shown(level: Either[String, Option[String]]): String =
    level.fold(_ => "(unknown)", _.getOrElse("(default)"))
}

/** Lists the subjects of the registry: one request for their names, then two for each subject shown. */
object SubjectList {

  def run(access: RegistryAccess, filter: Option[String], parallelism: Int): Either[String, Listing] =
    for {
      _        <- Download.parallel(parallelism)
      registry <- RegistryAccess.opened(access)
      listing  <- Using.resource(registry)(of(_, filter, parallelism))
    } yield listing

  /** The subjects whose name holds `filter`, in any case. */
  def of(registry: AdministeredRegistry, filter: Option[String], parallelism: Int): Either[String, Listing] = {
    val folded: String => String = _.toLowerCase(Locale.ROOT)
    val listed                   = for {
      names    <- registry.subjects()
      kept      = names.filter(name => filter.forall(part => folded(name).contains(folded(part)))).sorted
      subjects <- Parallel.traverse(kept, parallelism)(entry(registry, _))
    } yield Listing(subjects)

    listed.left.map(_.message)
  }

  private def entry(registry: AdministeredRegistry, name: String): Either[RegistryError, ListedSubject] =
    registry
      .versions(name, deleted = false)
      .map(versions => ListedSubject(name, versions, registry.level(Some(name)).left.map(_.message)))
}

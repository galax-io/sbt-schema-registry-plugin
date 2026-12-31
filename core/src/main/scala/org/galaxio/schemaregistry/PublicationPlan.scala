package org.galaxio.schemaregistry

import java.nio.file.{Files, Path}
import scala.annotation.tailrec
import scala.util.Try

/** A reference of a planned schema. */
enum PlannedReference {
  case Sibling(name: String, subject: String)
  case Versioned(name: String, subject: String, version: Int)
}

/** A registration with its file read and its references checked. */
final case class Planned(
    subject: String,
    file: Path,
    kind: SchemaKind,
    body: String,
    references: Seq[PlannedReference],
    normalize: Boolean,
) {

  /** The subjects of the same build this schema refers to. */
  def siblings: Seq[String] = references.collect { case PlannedReference.Sibling(_, other) => other }.distinct
}

/** What a build publishes, in the order of publication: a schema comes after the registrations it refers to, and otherwise the
  * written order holds. Every mistake the build holds is told at once, and then there is no plan.
  */
object PublicationPlan {

  def apply(registrations: Seq[SchemaRegistration], normalize: Boolean): Either[Seq[String], Seq[Planned]] = {
    val subjects          = registrations.map(_.subject).distinct
    val known             = subjects.toSet
    val (mistakes, plans) = registrations.map(read(_, known, normalize)).partitionMap(identity)
    val siblings          = registrations.groupMapReduce(_.subject)(siblingsOf(_, known))(_ ++ _)
    val (order, cycles)   = ordered(subjects.toVector, siblings)
    val repeated          = subjects.filter(subject => registrations.count(_.subject == subject) > 1)
    val problems          = mistakes.flatten ++ repeated.map(subject => s"$subject is registered twice") ++ cycles

    Either.cond(problems.isEmpty, order.flatMap(subject => plans.find(_.subject == subject)), problems)
  }

  private def siblingsOf(registration: SchemaRegistration, known: Set[String]): Seq[String] =
    registration.references.collect { case SchemaReference(_, other, None) if known(other) => other }

  private def read(registration: SchemaRegistration, known: Set[String], normalize: Boolean): Either[Seq[String], Planned] = {
    val subject                = registration.subject
    val path                   = registration.file.toPath
    val name                   = RegistrySubject.validName(subject)
    val kind                   = registration.kind
      .orElse(SchemaKind.values.find(known => path.toString.endsWith("." + known.extension)))
      .toRight(s"$subject: the type of ${registration.file} is not known by its extension: name it in the registration")
    val body                   = Try(Files.readString(path)).toEither.left
      .map(failure => s"$subject: cannot read ${registration.file}: ${failure.getClass.getSimpleName}")
    val (mistakes, references) = registration.references.map(reference(subject, _, known)).partitionMap(identity)

    (name, kind, body) match {
      case (Right(_), Right(read), Right(text)) if mistakes.isEmpty =>
        Right(Planned(subject, path, read, text, references, registration.normalize.getOrElse(normalize)))
      case _                                                        => Left(Seq(name, kind, body).flatMap(_.left.toOption) ++ mistakes)
    }
  }

  private def reference(subject: String, written: SchemaReference, known: Set[String]): Either[String, PlannedReference] =
    written.version match {
      case Some(version) if version >= 1  =>
        RegistrySubject
          .validName(written.subject)
          .left
          .map(reason => s"$subject: $reason")
          .map(_ => PlannedReference.Versioned(written.name, written.subject, version))
      case Some(version)                  => Left(s"$subject: the version of the reference ${written.name} must be 1 or more, not $version")
      case None if known(written.subject) => Right(PlannedReference.Sibling(written.name, written.subject))
      case None                           =>
        Left(
          s"$subject: the reference ${written.name} names ${written.subject}, which this build does not register: give its version",
        )
    }

  /** The subjects in the order of publication, and every cycle of references among them. */
  private def ordered(subjects: Vector[String], siblings: Map[String, Seq[String]]): (Vector[String], Vector[String]) = {
    @tailrec def place(
        left: Vector[String],
        placed: Vector[String],
        cycles: Vector[String],
    ): (Vector[String], Vector[String]) = {
      val waiting = left.toSet
      left.find(subject => !siblings.getOrElse(subject, Seq.empty).exists(waiting)) match {
        case Some(next) => place(left.filterNot(_ == next), placed :+ next, cycles)
        case None       =>
          left.headOption match {
            case None        => (placed, cycles)
            case Some(first) =>
              val cycle = walk(Vector(first), first, waiting)
              place(left.filterNot(cycle.toSet), placed, cycles :+ s"a cycle of references: ${cycle.mkString(" -> ")}")
          }
      }
    }

    @tailrec def walk(path: Vector[String], last: String, waiting: Set[String]): Vector[String] =
      siblings.getOrElse(last, Seq.empty).find(waiting) match {
        case Some(next) if path.contains(next) => path.drop(path.indexOf(next)) :+ next
        case Some(next)                        => walk(path :+ next, next, waiting)
        case None                              => path
      }

    place(subjects, Vector.empty, Vector.empty)
  }
}

package org.galaxio.schemaregistry

import scala.annotation.tailrec

/** Parses a schema with everything it refers to. */
trait SchemaParser {

  /** Why the schema does not parse. `referred` holds every schema it refers to, directly or through another. */
  def parse(schema: Schema, referred: Map[SubjectVersion, Schema]): Either[String, Unit]
}

/** Parses the schemas of a plan and writes nothing. A sibling is taken from the build, a reference with a version from the
  * registry, each version read once.
  */
object Validation {

  /** The version a schema of the build stands under; no registry gives it to a schema. */
  private val OfTheBuild = 0

  /** The versions read from the registry and those it did not give. */
  private final case class Read(known: Map[SubjectVersion, Schema], unread: Map[SubjectVersion, RegistryError])

  private final case class Progress(read: Read, broken: Set[String], report: PublicationReport) {
    def refuse(subject: String, line: String, cause: Option[Throwable] = None): Progress = copy(
      broken = broken + subject,
      report = report.copy(problems = report.problems :+ line, causes = report.causes ++ cause),
    )
  }

  def apply(plan: Seq[Planned], registry: Registry, parser: SchemaParser): PublicationReport =
    plan
      .foldLeft(Progress(Read(Map.empty, Map.empty), Set.empty, PublicationReport(Seq.empty, Seq.empty, Seq.empty))) {
        (progress, planned) =>
          planned.siblings.find(progress.broken) match {
            case Some(sibling) =>
              val skipped = s"${planned.subject} is not checked: it refers to $sibling, which does not parse"
              progress.copy(
                broken = progress.broken + planned.subject,
                report = progress.report.copy(warnings = progress.report.warnings :+ skipped),
              )
            case None          => parsed(progress, planned, registry, parser)
          }
      }
      .report

  private def parsed(progress: Progress, planned: Planned, registry: Registry, parser: SchemaParser): Progress = {
    val references = planned.references.map {
      case PlannedReference.Sibling(name, subject)            => Reference(name, subject, OfTheBuild)
      case PlannedReference.Versioned(name, subject, version) => Reference(name, subject, version)
    }
    val schema     = Schema(planned.subject, OfTheBuild, planned.kind, planned.body, references)

    val (read, missing) = withReferred(schema.referred, Set.empty, progress.read, registry)
    val after           = progress.copy(read = read)
    val at              = s"${planned.subject} (${planned.file})"

    missing match {
      case Some(error) => after.refuse(planned.subject, s"$at: ${error.message}", error.cause)
      case None        =>
        val told = after.copy(read = read.copy(known = read.known.updated(schema.key, schema)))
        parser.parse(schema, read.known) match {
          case Left(reason) => told.refuse(planned.subject, s"$at: $reason")
          case Right(())    => told.copy(report = told.report.copy(done = told.report.done :+ s"${planned.subject}: valid"))
        }
    }
  }

  /** Everything that `wanted` leads to, read where it is not known yet, or why one of them was not given. */
  @tailrec private def withReferred(
      wanted: Seq[SubjectVersion],
      seen: Set[SubjectVersion],
      read: Read,
      registry: Registry,
  ): (Read, Option[RegistryError]) =
    wanted.filterNot(seen) match {
      case next +: rest =>
        read.unread.get(next) match {
          case Some(error) => (read, Some(error))
          case None        =>
            read.known.get(next).fold(registry.version(next.subject, next.version))(Right(_)) match {
              case Left(error)   => (read.copy(unread = read.unread.updated(next, error)), Some(error))
              case Right(schema) =>
                val known = read.known.updated(next, schema)
                withReferred(rest ++ schema.referred, seen + next, read.copy(known = known), registry)
            }
        }
      case _            => (read, None)
    }
}

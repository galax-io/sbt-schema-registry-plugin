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

  private final case class Progress(known: Map[SubjectVersion, Schema], broken: Set[String], report: PublicationReport) {
    def refuse(subject: String, line: String, cause: Option[Throwable] = None): Progress = copy(
      broken = broken + subject,
      report = report.copy(problems = report.problems :+ line, causes = report.causes ++ cause),
    )
  }

  def apply(plan: Seq[Planned], registry: Registry, parser: SchemaParser): PublicationReport =
    plan
      .foldLeft(Progress(Map.empty, Set.empty, PublicationReport(Seq.empty, Seq.empty, Seq.empty))) { (progress, planned) =>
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

    withReferred(schema.referred, progress.known, registry) match {
      case Left(error)  =>
        progress.refuse(planned.subject, s"${planned.subject} (${planned.file}): ${error.message}", error.cause)
      case Right(known) =>
        val read = progress.copy(known = known.updated(schema.key, schema))
        parser.parse(schema, known) match {
          case Left(reason) => read.refuse(planned.subject, s"${planned.subject} (${planned.file}): $reason")
          case Right(())    => read.copy(report = read.report.copy(done = read.report.done :+ s"${planned.subject}: valid"))
        }
    }
  }

  @tailrec private def withReferred(
      wanted: Seq[SubjectVersion],
      known: Map[SubjectVersion, Schema],
      registry: Registry,
  ): Either[RegistryError, Map[SubjectVersion, Schema]] =
    wanted.filterNot(known.contains) match {
      case next +: rest =>
        registry.version(next.subject, next.version) match {
          case Left(error)   => Left(error)
          case Right(schema) => withReferred(rest ++ schema.referred, known.updated(next, schema), registry)
        }
      case _            => Right(known)
    }
}

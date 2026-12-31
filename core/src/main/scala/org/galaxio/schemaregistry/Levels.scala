package org.galaxio.schemaregistry

import scala.util.Using

/** Writes the compatibility levels of a build: the global one first, then those of the subjects by their names. One that is
  * refused leaves the others to be written.
  */
object Levels {

  private val Empty = PublicationReport(Seq.empty, Seq.empty, Seq.empty)
  private val Unset = Empty.copy(warnings = Seq("no compatibility level is set in the build, so nothing is changed"))

  def run(
      access: RegistryAccess,
      global: Option[CompatibilityLevel],
      subjects: Map[String, CompatibilityLevel],
  ): Either[String, PublicationReport] =
    subjects.keys.toSeq.sorted.map(RegistrySubject.validName).collectFirst { case Left(reason) => reason } match {
      case Some(reason)                               => Left(reason)
      case None if global.isEmpty && subjects.isEmpty => Right(Unset)
      case None                                       => RegistryAccess.opened(access).map(Using.resource(_)(of(_, global, subjects)))
    }

  def of(
      registry: AdministeredRegistry,
      global: Option[CompatibilityLevel],
      subjects: Map[String, CompatibilityLevel],
  ): PublicationReport = {
    val named  = subjects.toSeq.sortBy { case (subject, _) => subject }.map { case (subject, level) => Option(subject) -> level }
    val wanted = global.map(Option.empty[String] -> _).toSeq ++ named

    if (wanted.isEmpty) Unset
    else
      wanted.foldLeft(Empty) { case (report, (subject, level)) =>
        val shown = subject.getOrElse("global")
        registry.setLevel(subject, level) match {
          case Right(())   => report.copy(done = report.done :+ s"$shown: compatibility level set to ${level.written}")
          case Left(error) =>
            report.copy(problems = report.problems :+ s"$shown: ${error.message}", causes = report.causes ++ error.cause)
        }
      }
  }
}

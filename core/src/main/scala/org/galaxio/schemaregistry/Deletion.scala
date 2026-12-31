package org.galaxio.schemaregistry

import scala.util.Using

/** What `schemaRegistryDelete` was asked to remove. */
final case class Removal(subject: String, version: Option[Int], permanent: Boolean)

/** Deletes what is named and nothing else: one subject or one of its versions, softly unless `--permanent`. */
object Deletion {

  val Usage = "usage: schemaRegistryDelete <subject> [<version>] [--permanent]"

  private val ForGood = "--permanent"
  private val Empty   = PublicationReport(Seq.empty, Seq.empty, Seq.empty)

  def parsed(arguments: Seq[String]): Either[String, Removal] = {
    val (flags, named) = arguments.partition(_.startsWith("--"))
    val versioned      = named.drop(1).map(_.toIntOption.filter(_ > 0))

    for {
      _       <- Either.cond(flags.isEmpty || flags == Seq(ForGood), (), Usage)
      _       <- Either.cond(versioned.sizeIs <= 1 && versioned.forall(_.isDefined), (), Usage)
      subject <- named.headOption.toRight(Usage).flatMap(RegistrySubject.validName)
    } yield Removal(subject, versioned.flatten.headOption, flags.nonEmpty)
  }

  def run(access: RegistryAccess, arguments: Seq[String]): Either[String, PublicationReport] =
    for {
      removal  <- parsed(arguments)
      registry <- RegistryAccess.opened(access)
    } yield Using.resource(registry)(of(_, removal))

  def of(registry: AdministeredRegistry, removal: Removal): PublicationReport = {
    def refused(reason: String, cause: Option[Throwable] = None): PublicationReport =
      Empty.copy(problems = Seq(s"${removal.subject}: $reason"), causes = cause.toSeq)

    registry.delete(removal.subject, removal.version, removal.permanent) match {
      case Left(error)                        => refused(error.message, error.cause)
      case Right(Deleted.StillLive(reason))   => refused(s"$reason; delete it first without $ForGood")
      case Right(Deleted.SoftAlready(reason)) => refused(s"$reason; add $ForGood to delete it for good")
      case Right(Deleted.Versions(numbers))   => Empty.copy(done = Seq(s"${removal.subject}: ${told(removal, numbers)}"))
    }
  }

  private def told(removal: Removal, numbers: Seq[Int]): String = {
    val done = if (removal.permanent) "permanently deleted" else "soft-deleted"

    numbers.sorted match {
      case Seq()     => "the registry holds nothing of it"
      case Seq(only) => s"$done version $only"
      case several   => s"$done versions ${several.mkString(", ")}"
    }
  }
}

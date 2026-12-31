package org.galaxio.schemaregistry

import scala.concurrent.duration.*

/** A `RetryingRegistry` for the requests that look after a registry. */
final class RetryingAdministeredRegistry(registry: AdministeredRegistry, retries: Int, timeout: FiniteDuration, timer: Timer)
    extends AdministeredRegistry {

  private val reads = RetryingRegistry(registry, retries, timeout, timer)
  private val retry = Retry(retries, timeout, timer)

  export reads.{close, latest, subjects, version}

  def versions(subject: String, deleted: Boolean): Either[RegistryError, Seq[Int]] =
    attempt(s"listing the versions of $subject")(registry.versions(subject, deleted))

  def level(subject: Option[String]): Either[RegistryError, Option[String]] =
    attempt(s"reading the compatibility level of ${subject.getOrElse("the registry")}")(registry.level(subject))

  def setLevel(subject: Option[String], level: CompatibilityLevel): Either[RegistryError, Unit] =
    retry.write(s"setting the compatibility level of ${subject.getOrElse("the registry")}", "set")(
      registry.setLevel(subject, level),
    )(registry.level(subject).map(held => Option.when(held.contains(level.written))(())))

  def delete(subject: String, version: Option[Int], permanent: Boolean): Either[RegistryError, Deleted] =
    retry.write(s"deleting $subject", "deleted")(registry.delete(subject, version, permanent))(
      done(subject, version, permanent),
    )

  /** What the registry holds tells whether a deletion was made: nothing when the target is still there to delete. */
  private def done(subject: String, version: Option[Int], permanent: Boolean): Either[RegistryError, Option[Deleted]] = {
    val held: Seq[Int] => Boolean  = numbers => version.fold(numbers.nonEmpty)(numbers.contains)
    val named: Seq[Int] => Deleted = numbers => Deleted.Versions(version.fold(numbers)(Seq(_)))

    if (permanent)
      registry.versions(subject, deleted = true).map(left => Option.when(!held(left))(named(Seq.empty)))
    else
      registry.versions(subject, deleted = false).flatMap { live =>
        if (held(live)) Right(Option.empty)
        else registry.versions(subject, deleted = true).map(all => Option.when(held(all))(named(all)))
      }
  }

  private def attempt[A](what: String)(call: => Either[RegistryError, A]): Either[RegistryError, A] = retry(what)(call)(call)
}

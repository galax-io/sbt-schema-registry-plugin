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

  /** What is to be removed is read first: after a failure, only its absence says that the deletion was made. */
  def delete(subject: String, version: Option[Int], permanent: Boolean): Either[RegistryError, Deleted] =
    targets(subject, version, permanent).flatMap { before =>
      retry.write(s"deleting $subject", "deleted")(registry.delete(subject, version, permanent))(
        registry
          .versions(subject, deleted = permanent)
          .map(left => Option.when(before.nonEmpty && !left.exists(before.contains))(Deleted.Versions(before))),
      )
    }

  /** The versions that a deletion removes: a soft one the live ones, one for good all that the registry holds. */
  private def targets(subject: String, version: Option[Int], permanent: Boolean): Either[RegistryError, Seq[Int]] =
    versions(subject, deleted = permanent).map(_.filter(number => version.forall(_ == number)))

  private def attempt[A](what: String)(call: => Either[RegistryError, A]): Either[RegistryError, A] = retry(what)(call)(call)
}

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

  private def attempt[A](what: String)(call: => Either[RegistryError, A]): Either[RegistryError, A] = retry(what)(call)(call)
}

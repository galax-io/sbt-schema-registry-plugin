package org.galaxio.schemaregistry

import scala.concurrent.duration.*

/** A `RetryingRegistry` that also writes: after a write that may have reached the registry it looks the schema up, and writes
  * again only when the registry does not have it and the deadline has not passed.
  */
final class RetryingPublishingRegistry(registry: PublishingRegistry, retries: Int, timeout: FiniteDuration, timer: Timer)
    extends PublishingRegistry {

  private val reads = RetryingRegistry(registry, retries, timeout, timer)
  private val retry = Retry(retries, timeout, timer)

  export reads.{close, latest, subjects, version}

  def register(subject: String, draft: Draft): Either[RegistryError, Registered] =
    retry.write(s"registering $subject", "written")(registry.register(subject, draft)) {
      registry.find(subject, draft).map {
        case Found.Version(id, version)           => Some(Registered(id, Some(version)))
        case Found.Unregistered | Found.NoSubject => None
      }
    }

  def check(subject: String, draft: Draft): Either[RegistryError, Seq[String]] =
    attempt(s"checking $subject")(registry.check(subject, draft))

  def find(subject: String, draft: Draft): Either[RegistryError, Found] =
    attempt(s"looking $subject up")(registry.find(subject, draft))

  private def attempt[A](what: String)(call: => Either[RegistryError, A]): Either[RegistryError, A] = retry(what)(call)(call)
}

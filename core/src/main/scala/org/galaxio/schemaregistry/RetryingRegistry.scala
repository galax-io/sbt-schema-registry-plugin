package org.galaxio.schemaregistry

import scala.concurrent.duration.*

/** Tries a registry again after a failure that may pass, all within one deadline per request. */
final class RetryingRegistry(registry: Registry, retries: Int, timeout: FiniteDuration, timer: Timer) extends Registry {

  private val retry = Retry(retries, timeout, timer)

  def version(subject: String, version: Int): Either[RegistryError, Schema] =
    attempt(s"reading version $version of $subject")(registry.version(subject, version))

  def latest(subject: String): Either[RegistryError, Schema] =
    attempt(s"reading the latest version of $subject")(registry.latest(subject))

  def subjects(): Either[RegistryError, Seq[String]] = attempt("listing the subjects")(registry.subjects())

  def close(): Unit = registry.close()

  private def attempt[A](what: String)(call: => Either[RegistryError, A]): Either[RegistryError, A] = retry(what)(call)(call)
}

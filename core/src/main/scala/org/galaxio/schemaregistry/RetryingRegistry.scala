package org.galaxio.schemaregistry

import scala.annotation.tailrec
import scala.concurrent.duration.*

/** Tries a registry again after a failure that may pass, all within one deadline per request. */
final class RetryingRegistry(registry: Registry, retries: Int, timeout: FiniteDuration, timer: Timer) extends Registry {

  def version(subject: String, version: Int): Either[RegistryError, Schema] =
    attempt(s"reading version $version of $subject")(registry.version(subject, version))

  def latest(subject: String): Either[RegistryError, Schema] =
    attempt(s"reading the latest version of $subject")(registry.latest(subject))

  def subjects(): Either[RegistryError, Seq[String]] = attempt("listing the subjects")(registry.subjects())

  def close(): Unit = registry.close()

  private def attempt[A](what: String)(call: => Either[RegistryError, A]): Either[RegistryError, A] = {
    val deadline = timer.now() + timeout

    @tailrec def again(left: Int, pause: FiniteDuration): Either[RegistryError, A] =
      timer.await(deadline - timer.now())(call) match {
        case None                                                                                 => Left(RegistryError.TimedOut(s"$what: no answer within $timeout"))
        case Some(Left(_: RegistryError.Transient)) if left > 0 && pause < deadline - timer.now() =>
          timer.sleep(pause)
          again(left - 1, pause * 2)
        case Some(answer)                                                                         => answer
      }

    again(retries, 100.millis)
  }
}

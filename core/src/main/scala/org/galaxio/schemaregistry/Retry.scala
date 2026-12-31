package org.galaxio.schemaregistry

import scala.annotation.tailrec
import scala.concurrent.duration.*

/** Tries a request again after a failure that may pass, all within one deadline. */
private[schemaregistry] final class Retry(retries: Int, timeout: FiniteDuration, timer: Timer) {

  def timedOut(what: String): RegistryError = RegistryError.TimedOut(s"$what: no answer within $timeout")

  /** `first` once, then `next` for every other attempt. */
  def apply[A](
      what: String,
  )(first: => Either[RegistryError, A])(next: => Either[RegistryError, A]): Either[RegistryError, A] = {
    val deadline = timer.now() + timeout

    @tailrec def again(left: Int, pause: FiniteDuration, call: () => Either[RegistryError, A]): Either[RegistryError, A] =
      timer.await(deadline - timer.now())(call()) match {
        case None                                                                                 => Left(timedOut(what))
        case Some(Left(_: RegistryError.Transient)) if left > 0 && pause < deadline - timer.now() =>
          timer.sleep(pause)
          again(left - 1, pause * 2, () => next)
        case Some(answer)                                                                         => answer
      }

    again(retries, 100.millis, () => first)
  }
}

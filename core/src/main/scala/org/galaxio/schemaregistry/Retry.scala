package org.galaxio.schemaregistry

import scala.annotation.tailrec
import scala.concurrent.duration.*

/** Tries a request again after a failure that may pass, all within one deadline. */
private[schemaregistry] final class Retry(retries: Int, timeout: FiniteDuration, timer: Timer) {

  def timedOut(what: String): RegistryError = RegistryError.TimedOut(s"$what: no answer within $timeout")

  /** A write. Before every other attempt `found` asks whether the registry has done it already, and the write is made again
    * only when it has not and the deadline has not passed. `done` says what a write that ran out of time may have done.
    */
  def write[A](what: String, done: String)(
      call: => Either[RegistryError, A],
  )(found: => Either[RegistryError, Option[A]]): Either[RegistryError, A] = {
    val deadline = timer.now() + timeout

    def again: Either[RegistryError, A] =
      found.flatMap {
        case Some(already) => Right(already)
        case None          => if (timer.now() < deadline) call else Left(timedOut(what))
      }

    apply(what)(call)(again).left.map {
      case late: RegistryError.TimedOut => late.copy(message = s"${late.message}; the registry may have $done it")
      case other                        => other
    }
  }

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

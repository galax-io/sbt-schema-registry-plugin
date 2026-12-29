package org.galaxio.schemaregistry

import java.util.concurrent.{ExecutionException, FutureTask, TimeUnit, TimeoutException}
import scala.concurrent.duration.*

/** Time as the retries see it, so that a test needs no real pause. */
trait Timer {
  def now(): FiniteDuration

  def sleep(pause: FiniteDuration): Unit

  /** The result of the call, or nothing when it takes longer than `left`. */
  def await[A](left: FiniteDuration)(call: => A): Option[A]
}

object Timer {

  /** The clock of the JVM. A call runs on a thread of its own, which is left behind when it outlives its deadline. */
  val system: Timer = new Timer {
    def now(): FiniteDuration = System.nanoTime().nanos

    def sleep(pause: FiniteDuration): Unit = Thread.sleep(pause.toMillis) // scalafix:ok DisableSyntax.threadSleep

    def await[A](left: FiniteDuration)(call: => A): Option[A] = {
      val task   = FutureTask[A](() => call)
      val worker = Thread(task, "schema-registry-request")
      worker.setDaemon(true)
      worker.start()
      try Some(task.get(left.toNanos, TimeUnit.NANOSECONDS))
      catch {
        case _: TimeoutException        =>
          task.cancel(true)
          None
        case failed: ExecutionException => throw failed.getCause
      }
    }
  }
}

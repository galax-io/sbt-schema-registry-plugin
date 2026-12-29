package org.galaxio.schemaregistry

import org.scalatest.EitherValues
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import scala.concurrent.duration.*

/** A clock that moves only when somebody sleeps, and records the pauses. */
final class ManualTimer(expired: Boolean = false) extends Timer {
  private val slept  = new AtomicReference(Vector.empty[FiniteDuration])
  private val waited = new AtomicReference(Vector.empty[FiniteDuration])

  def pauses: Seq[FiniteDuration] = slept.get

  def awaited: Seq[FiniteDuration] = waited.get

  def now(): FiniteDuration = slept.get.foldLeft(Duration.Zero)(_ + _)

  def sleep(pause: FiniteDuration): Unit = {
    slept.updateAndGet(_ :+ pause)
    ()
  }

  def await[A](left: FiniteDuration)(call: => A): Option[A] = {
    waited.updateAndGet(_ :+ left)
    Option.unless(expired)(call)
  }
}

class RetryingRegistrySpec extends AnyFlatSpec with Matchers with EitherValues {

  private val found = TestSchemas.schema("a", 1)

  private def busy = RegistryError.Transient("busy")

  private final class Answering(answers: Either[RegistryError, Schema]*) extends Registry {
    val asked = new AtomicInteger(0)

    def version(subject: String, version: Int): Either[RegistryError, Schema] =
      answers(math.min(asked.getAndIncrement(), answers.size - 1))

    def latest(subject: String): Either[RegistryError, Schema] = version(subject, 0)

    def subjects(): Either[RegistryError, Seq[String]] = version("", 0).map(schema => Seq(schema.subject))

    def close(): Unit = ()
  }

  private def retrying(registry: Registry, timer: Timer, retries: Int = 3, timeout: FiniteDuration = 1.minute) =
    new RetryingRegistry(registry, retries, timeout, timer)

  "A passing failure" should "be tried again after pauses that double, until it succeeds" in {
    val registry = Answering(Left(busy), Left(busy), Right(found))
    val timer    = ManualTimer()

    retrying(registry, timer).version("a", 1).value shouldBe found

    registry.asked.get shouldBe 3
    timer.pauses shouldBe Seq(100.millis, 200.millis)
  }

  it should "be tried again no more often than asked" in {
    val registry = Answering(Left(busy))
    val timer    = ManualTimer()

    retrying(registry, timer).latest("a").left.value shouldBe busy

    registry.asked.get shouldBe 4
    timer.pauses shouldBe Seq(100.millis, 200.millis, 400.millis)
  }

  "A failure another attempt would repeat" should "not be tried again" in {
    val refused  = RegistryError.Permanent("not found")
    val registry = Answering(Left(refused))
    val timer    = ManualTimer()

    retrying(registry, timer).version("a", 1).left.value shouldBe refused

    registry.asked.get shouldBe 1
    timer.pauses shouldBe empty
  }

  "A request that outlives its deadline" should "end as timed out with no other attempt" in {
    val timer = ManualTimer(expired = true)

    val error = retrying(Answering(Left(busy)), timer).version("a", 1).left.value

    error shouldBe a[RegistryError.TimedOut]
    error.message should include("version 1 of a")
    timer.pauses shouldBe empty
  }

  "A pause that does not fit in what is left of the deadline" should "not be taken, and no further attempt made" in {
    val registry = Answering(Left(busy))
    val timer    = ManualTimer()

    retrying(registry, timer, timeout = 250.millis).version("a", 1).left.value shouldBe busy

    registry.asked.get shouldBe 2
    timer.pauses shouldBe Seq(100.millis)
    timer.awaited shouldBe Seq(250.millis, 150.millis)
  }

  it should "not be taken when it is exactly what is left of the deadline" in {
    val registry = Answering(Left(busy))
    val timer    = ManualTimer()

    retrying(registry, timer, timeout = 300.millis).version("a", 1).left.value shouldBe busy

    timer.pauses shouldBe Seq(100.millis)
  }

  "Listing the subjects" should "be tried again and end at the deadline like any other request" in {
    val registry = Answering(Left(busy), Right(found))

    retrying(registry, ManualTimer()).subjects().value shouldBe Seq("a")

    registry.asked.get shouldBe 2
    retrying(Answering(Right(found)), ManualTimer(expired = true)).subjects().left.value shouldBe a[RegistryError.TimedOut]
  }
}

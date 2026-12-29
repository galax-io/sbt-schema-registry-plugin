package org.galaxio.schemaregistry

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.util.concurrent.{CountDownLatch, TimeUnit}
import scala.concurrent.duration.*

class TimerSpec extends AnyFlatSpec with Matchers {

  "The timer" should "give up on a call that does not end within what is left" in {
    val release = CountDownLatch(1)
    val started = Timer.system.now()

    Timer.system.await(200.millis)(release.await(30, TimeUnit.SECONDS)) shouldBe None

    Timer.system.now() - started should be < 10.seconds
    release.countDown()
  }

  it should "give the result of a call that ends in time, or its failure" in {
    Timer.system.await(10.seconds)("done") shouldBe Some("done")

    the[IllegalStateException] thrownBy {
      Timer.system.await(10.seconds)(throw IllegalStateException("broken"))
    } should have message "broken"
  }

  it should "move its clock while it pauses" in {
    val before = Timer.system.now()

    Timer.system.sleep(50.millis)

    Timer.system.now() - before should be >= 50.millis
  }
}

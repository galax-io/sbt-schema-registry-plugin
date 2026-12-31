package org.galaxio.schemaregistry

import org.scalatest.EitherValues
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.concurrent.duration.*

class RetryingPublishingRegistrySpec extends AnyFlatSpec with Matchers with EitherValues {

  private val draft   = Draft(SchemaKind.Avro, "\"string\"", Seq.empty, normalize = false)
  private val write   = RegistryCall.Register("a", draft)
  private val lookup  = RegistryCall.Find("a", draft)
  private val busy    = RegistryError.Transient("busy")
  private val refused = RegistryError.Permanent("incompatible")

  private def failing(faults: WriteFault*): InMemoryRegistry = InMemoryRegistry(Seq.empty, writeFaults = Map("a" -> faults))

  private def retrying(registry: PublishingRegistry, timer: Timer, retries: Int = 3) =
    new RetryingPublishingRegistry(registry, retries, 1.minute, timer)

  "A write whose answer is lost" should "be looked for, and not made again" in {
    val registry = failing(WriteFault.LostAnswer)
    val timer    = ManualTimer()

    retrying(registry, timer).register("a", draft).value shouldBe Registered(1, Some(1))

    registry.calls shouldBe Seq(write, lookup)
    timer.pauses shouldBe Seq(100.millis)
  }

  "A write the registry did not take" should "be made again after the lookup finds nothing" in {
    val empty    = failing(WriteFault.Fails(busy))
    val versions = InMemoryRegistry(
      Seq(Schema("a", 1, SchemaKind.Avro, "\"int\"", Seq.empty)),
      writeFaults = Map("a" -> Seq(WriteFault.Fails(busy))),
    )

    retrying(empty, ManualTimer()).register("a", draft).value shouldBe Registered(1, Some(1))
    retrying(versions, ManualTimer()).register("a", draft).value shouldBe Registered(2, Some(2))

    empty.calls shouldBe Seq(write, lookup, write)
    versions.calls shouldBe Seq(write, lookup, write)
  }

  it should "be made no more often than the retries allow" in {
    val registry = failing(Seq.fill(4)(WriteFault.Fails(busy))*)

    retrying(registry, ManualTimer(), retries = 2).register("a", draft).left.value shouldBe busy

    registry.calls shouldBe Seq(write, lookup, write, lookup, write)
  }

  "A write the registry refuses" should "not be tried again" in {
    val registry = failing(WriteFault.Fails(refused))
    val timer    = ManualTimer()

    retrying(registry, timer).register("a", draft).left.value shouldBe refused

    registry.calls shouldBe Seq(write)
    timer.pauses shouldBe empty
  }

  "A write that outlives its deadline" should "end as timed out" in {
    val error = retrying(failing(), ManualTimer(expired = true)).register("a", draft).left.value

    error shouldBe a[RegistryError.TimedOut]
    error.message should include("registering a")
  }

  "A check and a lookup" should "be tried again like any read" in {
    val checking = RegistryCall.Check("a", draft)
    val registry = InMemoryRegistry(Seq.empty, failures = Map(checking -> busy, lookup -> busy))

    retrying(registry, ManualTimer(), retries = 1).check("a", draft).left.value shouldBe busy
    retrying(registry, ManualTimer(), retries = 1).find("a", draft).left.value shouldBe busy

    registry.calls shouldBe Seq(checking, checking, lookup, lookup)
  }
}

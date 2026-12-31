package org.galaxio.schemaregistry

import org.scalatest.EitherValues
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.concurrent.duration.*

class RetryingAdministeredRegistrySpec extends AnyFlatSpec with Matchers with EitherValues {

  private val write = RegistryCall.SetLevel(Some("a"), CompatibilityLevel.Full)
  private val read  = RegistryCall.Level(Some("a"))
  private val busy  = RegistryError.Transient("busy")

  private def failing(faults: WriteFault*): InMemoryRegistry = InMemoryRegistry(Seq.empty, writeFaults = Map("a" -> faults))

  private def set(registry: InMemoryRegistry): Either[RegistryError, Unit] =
    new RetryingAdministeredRegistry(registry, 3, 1.minute, ManualTimer()).setLevel(Some("a"), CompatibilityLevel.Full)

  "A level whose answer is lost" should "be read, and not written again" in {
    val registry = failing(WriteFault.LostAnswer)

    set(registry).value shouldBe ()
    registry.calls shouldBe Seq(write, read)
  }

  "A level the registry did not take" should "be written again after the read finds another" in {
    val registry = failing(WriteFault.Fails(busy))

    set(registry).value shouldBe ()
    registry.calls shouldBe Seq(write, read, write)
  }
}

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

  private val two = Seq(1, 2).map(Schema("a", _, SchemaKind.Avro, "\"string\"", Seq.empty))

  private def deleting(registry: InMemoryRegistry) = new RetryingAdministeredRegistry(registry, 3, 1.minute, ManualTimer())

  private def lost = InMemoryRegistry(two, writeFaults = Map("a" -> Seq(WriteFault.LostAnswer)))

  private def removal(version: Option[Int], permanent: Boolean) = RegistryCall.Delete("a", version, permanent)

  private def listing(deleted: Boolean) = RegistryCall.Versions("a", deleted)

  "A deletion whose answer is lost" should "be seen in the versions, and not made again" in {
    val registry = lost

    deleting(registry).delete("a", None, permanent = false).value shouldBe Deleted.Versions(Seq(1, 2))
    registry.calls shouldBe Seq(listing(deleted = false), removal(None, permanent = false), listing(deleted = false))
  }

  it should "name the one version it was asked for" in {
    val registry = lost

    deleting(registry).delete("a", Some(2), permanent = false).value shouldBe Deleted.Versions(Seq(2))
    registry.calls shouldBe Seq(listing(deleted = false), removal(Some(2), permanent = false), listing(deleted = false))
  }

  it should "name only the versions it removed, not one that was deleted before" in {
    val registry = InMemoryRegistry(two, writeFaults = Map("a" -> Seq(WriteFault.LostAnswer)), softDeleted = Set("a" -> 1))

    deleting(registry).delete("a", None, permanent = false).value shouldBe Deleted.Versions(Seq(2))
  }

  "A deletion of what is not there, whose first request fails," should "end with the refusal of the registry" in {
    Seq(("a", Some(99), true), ("nothing", None, true), ("nothing", None, false), ("a", Some(99), false)).foreach {
      case (subject, version, permanent) =>
        val registry = InMemoryRegistry(two, writeFaults = Map(subject -> Seq(WriteFault.Fails(busy))))

        deleting(registry).delete(subject, version, permanent).left.value.message should include("not found")
    }
  }

  it should "say that it is soft-deleted already when it is" in {
    val registry = softened(WriteFault.Fails(busy))

    deleting(registry).delete("a", None, permanent = false).value shouldBe Deleted.SoftAlready("it is soft-deleted")
  }

  "A deletion the registry refuses" should "not be made again" in {
    val registry = InMemoryRegistry(two)

    deleting(registry).delete("a", None, permanent = true).value shouldBe a[Deleted.StillLive]
    registry.calls shouldBe Seq(listing(deleted = true), removal(None, permanent = true))
  }

  "A deletion that keeps failing" should "end with the failure after the retries" in {
    val registry = InMemoryRegistry(two, writeFaults = Map("a" -> Seq.fill(5)(WriteFault.Fails(busy))))

    deleting(registry).delete("a", None, permanent = false).left.value.message should include("busy")
    registry.calls.count(_ == removal(None, permanent = false)) shouldBe 4
  }

  "A deletion the registry did not take" should "be made again after the versions show it" in {
    val registry = InMemoryRegistry(two, writeFaults = Map("a" -> Seq(WriteFault.Fails(busy))))

    deleting(registry).delete("a", None, permanent = false).value shouldBe Deleted.Versions(Seq(1, 2))
    registry.calls shouldBe Seq(
      listing(deleted = false),
      removal(None, permanent = false),
      listing(deleted = false),
      removal(None, permanent = false),
    )
  }

  "A level the registry did not take while another is set" should "be written again" in {
    val registry =
      InMemoryRegistry(Seq.empty, writeFaults = Map("a" -> Seq(WriteFault.Fails(busy))), levels = Map("a" -> "NONE"))

    set(registry).value shouldBe ()
    registry.calls shouldBe Seq(write, read, write)
  }

  private def softened(fault: WriteFault) =
    InMemoryRegistry(two, writeFaults = Map("a" -> Seq(fault)), softDeleted = Set("a" -> 1, "a" -> 2))

  "A deletion for good the registry did not take" should "be made again while the soft-deleted versions are held" in {
    Seq(None -> Seq(1, 2), Some(2) -> Seq(2)).foreach { case (version, numbers) =>
      val registry = softened(WriteFault.Fails(busy))

      deleting(registry).delete("a", version, permanent = true).value shouldBe Deleted.Versions(numbers)
      registry.calls shouldBe Seq(
        listing(deleted = true),
        removal(version, permanent = true),
        listing(deleted = true),
        removal(version, permanent = true),
      )
    }
  }

  "A deletion for good whose answer is lost" should "be seen in the versions that are left" in {
    Seq(None -> Seq(1, 2), Some(2) -> Seq(2)).foreach { case (version, numbers) =>
      val registry = softened(WriteFault.LostAnswer)

      deleting(registry).delete("a", version, permanent = true).value shouldBe Deleted.Versions(numbers)
      registry.calls shouldBe Seq(listing(deleted = true), removal(version, permanent = true), listing(deleted = true))
    }
  }

  "A read of the versions or of a level that keeps failing for a while" should "be made again as often as the retries say" in {
    Seq(listing(deleted = true), read).foreach { call =>
      val registry = InMemoryRegistry(two, failures = Map(call -> busy))
      val reading  = deleting(registry)
      val answer   =
        if (call == read) reading.level(Some("a")).left.value else reading.versions("a", deleted = true).left.value

      answer.message should include("busy")
      registry.calls shouldBe Seq.fill(4)(call)
    }
  }

  "A level of the registry itself that it did not take" should "be written again" in {
    val registry = InMemoryRegistry(Seq.empty, writeFaults = Map("" -> Seq(WriteFault.Fails(busy))))
    val global   = RegistryCall.SetLevel(None, CompatibilityLevel.Full)

    deleting(registry).setLevel(None, CompatibilityLevel.Full).value shouldBe ()
    registry.calls shouldBe Seq(global, RegistryCall.Level(None), global)
  }
}

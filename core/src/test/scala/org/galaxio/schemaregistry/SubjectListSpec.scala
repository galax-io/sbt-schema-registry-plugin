package org.galaxio.schemaregistry

import org.scalatest.EitherValues
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.concurrent.duration.*

class SubjectListSpec extends AnyFlatSpec with Matchers with EitherValues {

  private def registry(
      failures: Map[RegistryCall, RegistryError] = Map.empty,
      levels: Map[String, String] = Map("orders" -> "FULL"),
  ): InMemoryRegistry =
    InMemoryRegistry(
      Seq(
        TestSchemas.schema("users", 1),
        TestSchemas.schema("orders", 1),
        TestSchemas.schema("orders", 2),
        TestSchemas.schema("orders", 3),
      ),
      failures = failures,
      levels = levels,
    )

  "The list of subjects" should "show them by name with their versions and the level set for them" in {
    val listing = SubjectList.of(registry(), None, 1).value

    listing.lines shouldBe Seq(
      "Found 2 subject(s):",
      "  orders  (versions: 1..3, compat: FULL)",
      "  users   (versions: 1, compat: (default))",
    )
    listing.warnings shouldBe empty
  }

  it should "show none for a subject whose versions are gone" in {
    Listing(
      Seq(ListedSubject("gone", Seq.empty, Right(None))),
    ).lines.last shouldBe "  gone  (versions: none, compat: (default))"
  }

  it should "ask only about the subjects whose name holds the filter, in any case" in {
    val asked = registry()

    SubjectList.of(asked, Some("RDE"), 1).value.subjects.map(_.name) shouldBe Seq("orders")

    asked.calls shouldBe Seq(
      RegistryCall.Subjects,
      RegistryCall.Versions("orders", deleted = false),
      RegistryCall.Level(Some("orders")),
    )
  }

  it should "send one request for the names and two for each subject" in {
    val asked = registry()

    SubjectList.of(asked, None, 2).value

    asked.calls should have size 5
  }

  it should "call a level unknown when it cannot be read, and warn once" in {
    val refused = RegistryError.Permanent("forbidden")
    val asked   =
      registry(failures = Map(RegistryCall.Level(Some("orders")) -> refused, RegistryCall.Level(Some("users")) -> refused))

    val listing = SubjectList.of(asked, None, 1).value

    listing.lines.tail.foreach(_ should endWith("compat: (unknown))"))
    listing.warnings shouldBe Seq("the compatibility level of 2 subject(s) could not be read: forbidden")
  }

  it should "fail when the names or the versions cannot be read" in {
    val down = RegistryError.Permanent("unreachable")

    SubjectList.of(registry(failures = Map(RegistryCall.Subjects -> down)), None, 1).left.value shouldBe "unreachable"
    SubjectList
      .of(registry(failures = Map(RegistryCall.Versions("users", deleted = false) -> down)), None, 1)
      .left
      .value shouldBe "unreachable"
  }

  it should "be refused before any request when the parallelism is out of its range" in {
    val access = RegistryAccess(Seq("http://127.0.0.1:1"), 1.second, None, Map.empty, 0)

    Seq(0, 33).foreach { parallelism =>
      SubjectList.run(access, None, parallelism).left.value should include("schemaRegistryParallelism")
    }
  }

  it should "put the names in order whatever order the registry gives them in" in {
    val held = registry()

    val shuffled = new AdministeredRegistry {
      export held.{close, delete, latest, level, setLevel, version, versions}

      def subjects(): Either[RegistryError, Seq[String]] = held.subjects().map(_.reverse)
    }

    SubjectList.of(shuffled, None, 1).value.subjects.map(_.name) shouldBe Seq("orders", "users")
  }

  it should "say that there is none when no name holds the filter" in {
    SubjectList.of(registry(), Some("nothing"), 1).value.lines shouldBe Seq("Found 0 subject(s):")
  }

  it should "take the filter in any case against names in any case" in {
    val mixed = InMemoryRegistry(Seq(TestSchemas.schema("Orders-Value", 1)))

    SubjectList.of(mixed, Some("orders-v"), 1).value.subjects.map(_.name) shouldBe Seq("Orders-Value")
  }
}

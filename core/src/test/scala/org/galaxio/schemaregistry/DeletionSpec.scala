package org.galaxio.schemaregistry

import org.scalatest.EitherValues
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class DeletionSpec extends AnyFlatSpec with Matchers with EitherValues {

  private val versions = Seq(1, 2).map(Schema("a", _, SchemaKind.Avro, "\"string\"", Seq.empty))

  private def registry = InMemoryRegistry(versions)

  private def report(registry: InMemoryRegistry, version: Option[Int] = None, permanent: Boolean = false) =
    Deletion.of(registry, Removal("a", version, permanent))

  "The arguments of a deletion" should "name a subject, a version when one is meant and --permanent anywhere" in {
    Deletion.parsed(Seq("a")).value shouldBe Removal("a", None, permanent = false)
    Deletion.parsed(Seq("a", "2")).value shouldBe Removal("a", Some(2), permanent = false)
    Deletion.parsed(Seq("a", "--permanent")).value shouldBe Removal("a", None, permanent = true)
    Deletion.parsed(Seq("--permanent", "a", "2")).value shouldBe Removal("a", Some(2), permanent = true)
  }

  it should "be refused with the usage when they are anything else" in {
    val wrong = Seq(
      Seq.empty,
      Seq("--permanent"),
      Seq("a", "--force"),
      Seq("-h"),
      Seq("-p", "a"),
      Seq("a", "0"),
      Seq("a", "-1"),
      Seq("a", "latest"),
      Seq("a", "1", "2"),
      Seq("a", "--permanent", "--permanent"),
    )

    wrong.map(Deletion.parsed) shouldBe wrong.map(_ => Left(Deletion.Usage))
    Deletion.parsed(Seq("a/b")).left.value shouldBe "not a subject name: 'a/b'"
  }

  "A deletion" should "name the versions it deleted, softly and then for good" in {
    val held = registry

    report(held).done shouldBe Seq("a: soft-deleted versions 1, 2")
    report(held, permanent = true).done shouldBe Seq("a: permanently deleted versions 1, 2")
    report(registry, version = Some(2)).done shouldBe Seq("a: soft-deleted version 2")
  }

  it should "say how to go on when the registry asks for the other kind of deletion" in {
    val held = registry

    report(held, permanent = true).problems shouldBe Seq("a: it is not soft-deleted; delete it first without --permanent")
    report(held).problems shouldBe empty
    report(held).problems shouldBe
      Seq("a: it is soft-deleted; add --permanent to delete it for good")
  }

  it should "give the reason of a refusal" in {
    val refused = RegistryCall.Delete("a", None, permanent = false)
    val held    = InMemoryRegistry(versions, failures = Map(refused -> RegistryError.Permanent("another schema refers to it")))

    report(held).problems shouldBe Seq("a: another schema refers to it")
  }

  it should "say that nothing is held when a deletion for good names no version" in {
    val held = registry

    val gone = new AdministeredRegistry {
      export held.{close, latest, level, setLevel, subjects, version, versions}

      def delete(subject: String, version: Option[Int], permanent: Boolean): Either[RegistryError, Deleted] =
        Right(Deleted.Versions(Seq.empty))
    }

    Deletion.of(gone, Removal("a", None, permanent = true)).done shouldBe Seq("a: the registry holds nothing of it")
  }
}

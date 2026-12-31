package org.galaxio.schemaregistry

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.nio.file.Path

class PublicationSpec extends AnyFlatSpec with Matchers {

  private def planned(subject: String, siblings: String*): Planned =
    Planned(
      subject,
      Path.of(s"$subject.avsc"),
      SchemaKind.Avro,
      s"body of $subject",
      siblings.map(other => PlannedReference.Sibling(s"$other.name", other)),
      normalize = false,
    )

  private def draft(subject: String, references: (String, Int)*): Draft =
    Draft(
      SchemaKind.Avro,
      s"body of $subject",
      references.map((other, version) => Reference(s"$other.name", other, version)),
      normalize = false,
    )

  private def write(subject: String, references: (String, Int)*) = RegistryCall.Register(subject, draft(subject, references*))

  private def lookup(subject: String, references: (String, Int)*) = RegistryCall.Find(subject, draft(subject, references*))

  private val chain = Seq(planned("money"), planned("line", "money"), planned("order", "line"), planned("note"))

  "Registration" should "write in the order of the plan, each sibling in the version the write named" in {
    val registry = InMemoryRegistry(Seq(Schema("money", 4, SchemaKind.Avro, "older", Seq.empty)))

    val report = Publication.register(chain, registry)

    registry.calls shouldBe
      Seq(write("money"), write("line", "money" -> 5), write("order", "line" -> 1), write("note"))
    report shouldBe PublicationReport(
      Seq("money: version 5, id 2", "line: version 1, id 3", "order: version 1, id 4", "note: version 1, id 5"),
      Seq.empty,
      Seq.empty,
    )
  }

  it should "send a reference with a version as it is and each schema with its own normalizing" in {
    val pinned   = planned("line").copy(references = Seq(PlannedReference.Versioned("m", "money", 2)), normalize = true)
    val registry = InMemoryRegistry(Seq.empty)

    Publication.register(Seq(pinned), registry).problems shouldBe empty

    registry.calls shouldBe
      Seq(RegistryCall.Register("line", Draft(SchemaKind.Avro, "body of line", Seq(Reference("m", "money", 2)), true)))
  }

  "A registry that names no version on a write" should "be asked for the version of a referred schema only" in {
    val registry = InMemoryRegistry(Seq.empty, namesVersion = false)

    val report = Publication.register(Seq(planned("money"), planned("line", "money"), planned("note")), registry)

    registry.calls shouldBe
      Seq(write("money"), lookup("money"), write("line", "money" -> 1), write("note"))
    report.problems shouldBe empty
    report.done shouldBe Seq("money: version 1, id 1", "line: id 2", "note: id 3")
  }

  it should "leave out what refers to a schema whose version cannot be read" in {
    val cause    = new RuntimeException("reset")
    val registry = InMemoryRegistry(
      Seq.empty,
      failures = Map(lookup("money") -> RegistryError.Permanent("looking money up failed", Some(cause))),
      namesVersion = false,
    )

    val report = Publication.register(Seq(planned("money"), planned("line", "money")), registry)

    registry.calls shouldBe Seq(write("money"), lookup("money"))
    report.problems shouldBe Seq(
      "money: it is written, but its version cannot be read: looking money up failed",
      "line is not registered: it refers to money, which is not",
    )
    report.causes shouldBe Seq(cause)
  }

  it should "say so when the registry does not find what it has just written" in {
    val written  = InMemoryRegistry(Seq.empty, namesVersion = false)
    val registry = new PublishingRegistry {
      export written.{check, close, latest, register, subjects, version}

      def find(subject: String, draft: Draft): Either[RegistryError, Found] = Right(Found.Unregistered)
    }

    Publication.register(Seq(planned("money"), planned("line", "money")), registry).problems shouldBe Seq(
      "money: it is written, but its version cannot be read: the registry does not find it",
      "line is not registered: it refers to money, which is not",
    )
  }

  "A refused schema" should "take with it only what refers to it, directly or through another" in {
    val registry = InMemoryRegistry(
      Seq.empty,
      writeFaults = Map("money" -> Seq(WriteFault.Fails(RegistryError.Permanent("registering money failed")))),
    )

    val report = Publication.register(chain, registry)

    registry.calls shouldBe Seq(write("money"), write("note"))
    report.done shouldBe Seq("note: version 1, id 1")
    report.problems shouldBe Seq(
      "money: registering money failed",
      "line is not registered: it refers to money, which is not",
      "order is not registered: it refers to line, which is not",
    )
  }

  private def check(subject: String, references: (String, Int)*) = RegistryCall.Check(subject, draft(subject, references*))

  private def held(subject: String, version: Int, body: String, references: (String, Int)*): Schema =
    Schema(subject, version, SchemaKind.Avro, body, references.map((to, at) => Reference(s"$to.name", to, at)))

  private val registered = Seq(
    held("money", 3, "body of money"),
    held("line", 2, "body of line", "money"  -> 3),
    held("order", 1, "body of order", "line" -> 2),
  )

  "A compatibility check" should "check every schema, each sibling in the version the registry holds it in, and write nothing" in {
    val registry = InMemoryRegistry(registered, incompatible = Map("money" -> Seq("no default", "type changed")))

    val report = Publication.check(chain, registry)

    registry.calls shouldBe Seq(
      check("money"),
      lookup("money"),
      check("line", "money"  -> 3),
      lookup("line", "money" -> 3),
      check("order", "line"  -> 2),
      check("note"),
    )
    report shouldBe PublicationReport(
      Seq("line: compatible", "order: compatible", "note: compatible"),
      Seq.empty,
      Seq("money: incompatible: no default; type changed"),
    )
  }

  it should "check against the latest version of a sibling that the registry holds in another form, and say so" in {
    val registry = InMemoryRegistry(Seq(held("money", 1, "older"), held("money", 2, "old")))

    val report = Publication.check(Seq(planned("money"), planned("line", "money")), registry)

    registry.calls shouldBe
      Seq(check("money"), lookup("money"), RegistryCall.Latest("money"), check("line", "money" -> 2))
    report.problems shouldBe empty
    report.warnings shouldBe
      Seq("money differs from its latest version 2: what refers to it is checked against version 2")
  }

  it should "leave unchecked what refers to a sibling that the registry does not have, and so on along the chain" in {
    val registry = InMemoryRegistry(Seq.empty)

    val report = Publication.check(chain, registry)

    registry.calls shouldBe Seq(check("money"), lookup("money"), RegistryCall.Subjects, check("note"))
    report.problems shouldBe empty
    report.warnings shouldBe Seq(
      "line is not checked: the version of money, which it refers to, is not known to the registry",
      "order is not checked: the version of line, which it refers to, is not known to the registry",
    )
  }

  it should "read a sibling at most twice, however many refer to it" in {
    val registry  = InMemoryRegistry(Seq(held("money", 1, "older")))
    val referring = Seq(planned("money"), planned("a", "money"), planned("b", "money"), planned("c", "money"))

    Publication.check(referring, registry).problems shouldBe empty

    registry.calls.count {
      case RegistryCall.Check(_, _) => false
      case _                        => true
    } shouldBe 2
  }

  it should "fail when the registry cannot say, keep the cause and leave unchecked what needed the answer" in {
    val cause    = new RuntimeException("reset")
    val registry = InMemoryRegistry(
      registered,
      failures = Map(
        check("money")               -> RegistryError.Transient("checking money failed", Some(cause)),
        lookup("line", "money" -> 3) -> RegistryError.Permanent("looking line up failed"),
      ),
    )

    val report = Publication.check(chain, registry)

    report.problems shouldBe Seq("money: checking money failed", "line: looking line up failed")
    report.causes shouldBe Seq(cause)
    report.done shouldBe Seq("line: compatible", "note: compatible")
    report.warnings shouldBe
      Seq("order is not checked: the version of line, which it refers to, is not known to the registry")
  }

  it should "check what refers to an unchecked sibling against the latest version that the registry holds of it" in {
    val registry = InMemoryRegistry(Seq(held("line", 1, "older"), held("line", 2, "old"), held("order", 1, "older")))

    val report = Publication.check(chain.take(3), registry)

    registry.calls shouldBe Seq(
      check("money"),
      lookup("money"),
      RegistryCall.Subjects,
      RegistryCall.Latest("line"),
      check("order", "line" -> 2),
    )
    report.done shouldBe Seq("money: compatible", "order: compatible")
    report.problems shouldBe empty
    report.warnings shouldBe Seq(
      "line is not checked: the version of money, which it refers to, is not known to the registry; " +
        "what refers to line is checked against its latest version 2",
    )
  }

  private val deeper = chain.take(3) :+ planned("bill", "order")

  it should "list the subjects once, however many siblings are unchecked" in {
    val registry = InMemoryRegistry(Seq.empty)

    Publication.check(deeper, registry).problems shouldBe empty

    registry.calls.count(_ == RegistryCall.Subjects) shouldBe 1
  }

  it should "fail when the registry cannot say what it holds of an unchecked sibling" in {
    val unlisted = InMemoryRegistry(
      Seq.empty,
      failures = Map(RegistryCall.Subjects -> RegistryError.Permanent("listing the subjects failed")),
    )
    val unread   = InMemoryRegistry(
      Seq(held("line", 1, "older")),
      failures = Map(RegistryCall.Latest("line") -> RegistryError.Permanent("reading line failed")),
    )

    Publication.check(chain.take(3), unlisted).problems shouldBe Seq("line: listing the subjects failed")
    Publication.check(chain.take(3), unread).problems shouldBe Seq("line: reading line failed")
  }
}

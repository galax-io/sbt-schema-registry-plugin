package org.galaxio.schemaregistry

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*

class ValidationSpec extends AnyFlatSpec with Matchers {

  private final class Parsing(refused: Map[String, String] = Map.empty) extends SchemaParser {
    private val asked = new ConcurrentLinkedQueue[(Schema, Set[SubjectVersion])]

    def parsed: Seq[(Schema, Set[SubjectVersion])] = asked.asScala.toSeq

    def parse(schema: Schema, referred: Map[SubjectVersion, Schema]): Either[String, Unit] = {
      asked.add(schema -> referred.keySet)
      refused.get(schema.subject).toLeft(())
    }
  }

  private def planned(subject: String, references: PlannedReference*): Planned =
    Planned(subject, Path.of(s"$subject.avsc"), SchemaKind.Avro, s"body of $subject", references, normalize = false)

  private def sibling(subject: String) = PlannedReference.Sibling(s"$subject.name", subject)

  private def pinned(subject: String, version: Int) = PlannedReference.Versioned(s"$subject.name", subject, version)

  private def held(subject: String, version: Int, to: (String, Int)*): Schema =
    Schema(subject, version, SchemaKind.Avro, s"held $subject", to.map((other, at) => Reference(s"$other.name", other, at)))

  "Validation" should "parse each schema with its siblings from the build and nothing from the registry" in {
    val registry = InMemoryRegistry(Seq.empty)
    val parser   = Parsing()

    val report = Validation(Seq(planned("money"), planned("line", sibling("money"))), registry, parser)

    registry.calls shouldBe empty
    report shouldBe PublicationReport(Seq("money: valid", "line: valid"), Seq.empty, Seq.empty)
    parser.parsed.map((schema, seen) => (schema.subject, schema.references, seen)) shouldBe Seq(
      ("money", Seq.empty, Set.empty),
      ("line", Seq(Reference("money.name", "money", 0)), Set(SubjectVersion("money", 0))),
    )
  }

  it should "read each version a schema refers to once, with what that version refers to" in {
    val registry = InMemoryRegistry(Seq(held("base", 1), held("ext", 2, "base" -> 1)))
    val parser   = Parsing()

    val report = Validation(Seq(planned("a", pinned("ext", 2)), planned("b", pinned("ext", 2), sibling("a"))), registry, parser)

    report.problems shouldBe empty
    registry.calls shouldBe Seq(RegistryCall.Version("ext", 2), RegistryCall.Version("base", 1))
    parser.parsed.lastOption.map((_, seen) => seen) shouldBe
      Some(Set(SubjectVersion("base", 1), SubjectVersion("ext", 2), SubjectVersion("a", 0)))
  }

  it should "name every schema that does not parse with its file and leave out what refers to one" in {
    val parser = Parsing(refused = Map("money" -> "no such type", "note" -> "not a schema"))
    val plan   = Seq(
      planned("money"),
      planned("note"),
      planned("line", sibling("money")),
      planned("order", sibling("line")),
      planned("tag"),
    )

    val report = Validation(plan, InMemoryRegistry(Seq.empty), parser)

    report.done shouldBe Seq("tag: valid")
    report.problems shouldBe Seq("money (money.avsc): no such type", "note (note.avsc): not a schema")
    report.warnings shouldBe Seq(
      "line is not checked: it refers to money, which does not parse",
      "order is not checked: it refers to line, which does not parse",
    )
  }

  it should "ask for each version once, also when one of them cannot be read" in {
    val registry = InMemoryRegistry(Seq(held("ext", 2)))
    val refers   = Seq(pinned("ext", 2), pinned("gone", 9))

    val report = Validation(Seq(planned("a", refers*), planned("b", refers*)), registry, Parsing())

    registry.calls shouldBe Seq(RegistryCall.Version("ext", 2), RegistryCall.Version("gone", 9))
    report.problems should have size 2
  }

  it should "tell a version that cannot be read, keep the cause and go on" in {
    val cause    = new RuntimeException("reset")
    val registry = InMemoryRegistry(
      Seq.empty,
      failures = Map(RegistryCall.Version("ext", 2) -> RegistryError.Transient("reading version 2 of ext failed", Some(cause))),
    )
    val parser   = Parsing()

    val report = Validation(Seq(planned("a", pinned("ext", 2)), planned("b")), registry, parser)

    report.problems shouldBe Seq("a (a.avsc): reading version 2 of ext failed")
    report.causes shouldBe Seq(cause)
    report.done shouldBe Seq("b: valid")
    parser.parsed.map((schema, _) => schema.subject) shouldBe Seq("b")
  }

  it should "give every schema the reason the registry gave for a reference of a reference" in {
    val registry = InMemoryRegistry(
      Seq(held("ext", 2, "base" -> 1)),
      failures = Map(RegistryCall.Version("base", 1) -> RegistryError.Permanent("reading version 1 of base failed")),
    )
    val parser   = Parsing()

    val report = Validation(Seq(planned("a", pinned("ext", 2)), planned("b", pinned("ext", 2))), registry, parser)

    report.problems shouldBe
      Seq("a (a.avsc): reading version 1 of base failed", "b (b.avsc): reading version 1 of base failed")
    registry.calls shouldBe Seq(RegistryCall.Version("ext", 2), RegistryCall.Version("base", 1))
    parser.parsed shouldBe empty
  }
}

package org.galaxio.schemaregistry

import org.scalatest.EitherValues
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.io.File

class PublicationPlanSpec extends AnyFlatSpec with Matchers with EitherValues with TempFolder {

  private def file(name: String, body: String = "{}"): File = write(name, body).toFile

  private def registration(subject: String, to: String*): SchemaRegistration =
    SchemaRegistration(subject, file(s"$subject.avsc"), to.map(other => SchemaReference(other, other)))

  private def order(registrations: SchemaRegistration*): Seq[String] =
    PublicationPlan(registrations, normalize = false).value.map(_.subject)

  private def problems(registrations: SchemaRegistration*): Seq[String] =
    PublicationPlan(registrations, normalize = false).left.value

  "A publication plan" should "put a sibling before what refers to it and keep the written order of the rest" in {
    order(
      registration("note"),
      registration("order", "line", "money"),
      registration("line", "money"),
      registration("tag"),
      registration("money"),
    ) shouldBe Seq("note", "tag", "money", "line", "order")
  }

  it should "name every subject of a cycle" in {
    val found = problems(registration("free"), registration("a", "b"), registration("b", "c"), registration("c", "a"))

    found shouldBe Seq("a cycle of references: a -> b -> c -> a")
  }

  it should "take a reference of a schema to itself for a cycle" in {
    problems(registration("a", "a")) shouldBe Seq("a cycle of references: a -> a")
  }

  it should "ask for a version of a reference to a subject that the build does not register" in {
    problems(registration("line", "money")) shouldBe
      Seq("line: the reference money names money, which this build does not register: give its version")
  }

  it should "tell every mistake of the build at once" in {
    val found = problems(
      registration("note"),
      registration("note"),
      SchemaRegistration("gone", folder.resolve("gone.avsc").toFile),
      SchemaRegistration("odd", file("odd.txt")),
      registration(".."),
      SchemaRegistration("old", file("old.avsc"), Seq(SchemaReference("x", "other", 0))),
    )

    found should have size 5
    found.mkString("\n") should (
      include("note is registered twice") and include("gone.avsc") and include("odd.txt") and
        include("not a subject name: '..'") and include("old: the version of the reference x must be 1 or more, not 0")
    )
  }

  it should "refuse a reference with a version whose subject is not a name" in {
    val bad = SchemaRegistration("a", file("a.avsc"), Seq(SchemaReference("x", "..", 1)))

    problems(bad) should have size 1
    problems(bad).mkString should include("not a subject name: '..'")
  }

  it should "take the type from the extension of the file unless it is named" in {
    val planned = PublicationPlan(
      Seq(
        SchemaRegistration("a", file("a.avsc")),
        SchemaRegistration("p", file("p.proto")),
        SchemaRegistration("j", file("j.json")),
        SchemaRegistration("x", file("x.avsc"), kind = Some(SchemaKind.Json)),
      ),
      normalize = false,
    ).value

    planned.map(_.kind) shouldBe Seq(SchemaKind.Avro, SchemaKind.Protobuf, SchemaKind.Json, SchemaKind.Json)
  }

  it should "keep the body of the file as it is written" in {
    val written = "{ \"type\" : \"string\" }\n"

    PublicationPlan(Seq(SchemaRegistration("a", file("a.avsc", written))), normalize = false).value.map(_.body) shouldBe
      Seq(written)
  }

  it should "not order by a reference that has a version" in {
    val pinned  = SchemaRegistration("line", file("line.avsc"), Seq(SchemaReference("money", "money", 2)))
    val planned = PublicationPlan(Seq(pinned, registration("money", "line")), normalize = false).value

    planned.map(_.subject) shouldBe Seq("line", "money")
    planned.head.references shouldBe Seq(PlannedReference.Versioned("money", "money", 2))
    planned.last.references shouldBe Seq(PlannedReference.Sibling("line", "line"))
  }

  it should "let the registration decide about normalizing over the project" in {
    val registrations = Seq(
      registration("a"),
      registration("b").copy(normalize = Some(false)),
      registration("c").copy(normalize = Some(true)),
    )

    PublicationPlan(registrations, normalize = true).value.map(_.normalize) shouldBe Seq(true, false, true)
    PublicationPlan(registrations, normalize = false).value.map(_.normalize) shouldBe Seq(false, false, true)
  }
}

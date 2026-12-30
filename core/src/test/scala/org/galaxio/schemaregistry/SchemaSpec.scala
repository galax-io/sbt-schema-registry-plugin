package org.galaxio.schemaregistry

import org.scalatest.EitherValues
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class SchemaSpec extends AnyFlatSpec with Matchers with EitherValues {

  "A schema kind" should "be Avro when the registry names no type" in {
    Seq(None, Some(""), Some("AVRO")).map(SchemaKind.fromRegistry(_).value) shouldBe Seq.fill(3)(SchemaKind.Avro)
  }

  it should "give each type its own file extension" in {
    Seq("AVRO", "PROTOBUF", "JSON").map(name => SchemaKind.fromRegistry(Some(name)).value.extension) shouldBe
      Seq("avsc", "proto", "json")
  }

  it should "refuse a type it does not know" in {
    SchemaKind.fromRegistry(Some("THRIFT")).left.value should include("THRIFT")
  }

  "A schema" should "name its file by subject, version and type" in {
    Schema("orders-value", 3, SchemaKind.Protobuf, "syntax = \"proto3\";", Seq.empty).fileName shouldBe "orders-value-3.proto"
  }

  private def fileName(subject: String): String = Schema(subject, 1, SchemaKind.Avro, "{}", Seq.empty).fileName

  it should "write each character that Windows refuses, and %, as %xXX in the name of its file" in {
    fileName("a<b>c:d\"e|f?g*h%i") shouldBe "a%x3Cb%x3Ec%x3Ad%x22e%x7Cf%x3Fg%x2Ah%x25i-1.avsc"
  }

  it should "leave every other character of a name as it is" in {
    val names = Seq("orders-value", "orders.v2 value", "caf\u00e9_(x)+[y]{z}!~#$&',;=@^`", ".ctx")

    names.map(fileName) shouldBe names.map(name => s"$name-1.avsc")
  }

  it should "keep its file from being taken for a Windows device" in {
    Seq("nul.value", "con.x", "COM1.a", "con .x", "lpt\u00b9.a", "Prn.x", "aux.x").map(fileName) shouldBe Seq(
      "%x6Eul.value-1.avsc",
      "%x63on.x-1.avsc",
      "%x43OM1.a-1.avsc",
      "%x63on .x-1.avsc",
      "%x6Cpt\u00b9.a-1.avsc",
      "%x50rn.x-1.avsc",
      "%x61ux.x-1.avsc",
    )
  }

  it should "count the last port of each kind and the superscript digits as devices" in {
    Seq("com9.x", "lpt9.x", "com\u00b2.x", "com\u00b3.x").map(fileName) shouldBe
      Seq("%x63om9.x-1.avsc", "%x6Cpt9.x-1.avsc", "%x63om\u00b2.x-1.avsc", "%x63om\u00b3.x-1.avsc")
  }

  it should "leave a name that only looks like a device as it is" in {
    val names = Seq("console", "console.x", "nul", "aux-value", "com0.x", "a.nul", " nul.x")

    names.map(fileName) shouldBe names.map(name => s"$name-1.avsc")
  }

  it should "give different names different files, also a name written like the encoding of another" in {
    val names = Seq("a:b", "a%x3Ab", "a%x25x3Ab", "con.x", "%x63on.x", "%x25x63on.x", "a_b", "a<b", "a>b")

    names.map(fileName(_).toLowerCase(java.util.Locale.ROOT)).distinct should have size names.size.toLong
  }

  "A listed subject" should "be accepted when it can be asked for" in {
    val subjects = Seq(
      RegistrySubject.pinned("orders-value", 1),
      RegistrySubject.latest("orders.v2 value"),
      RegistrySubject.matching("orders-.*"),
    )
    subjects.map(RegistrySubject.validate(_).value) shouldBe subjects
  }

  it should "be refused, not thrown, for a version below 1" in {
    RegistrySubject.validate(RegistrySubject.pinned("orders-value", 0)).left.value should include("orders-value")
  }

  it should "be refused for an empty name or a name that could leave the folder" in {
    val names    = Seq("", "a/b", "a\\b", "a\tb", "a\nb")
    val subjects = names.map(RegistrySubject.latest) ++ names.map(RegistrySubject.pinned(_, 1))
    subjects.map(RegistrySubject.validate).filter(_.isRight) shouldBe empty
  }

  it should "be refused for a pattern that is not a regular expression" in {
    RegistrySubject.validate(RegistrySubject.matching("users-(")).left.value should include("users-(")
  }

  it should "be refused for a name that is a step of a path" in {
    val names    = Seq(".", "..")
    val subjects = names.map(RegistrySubject.latest) ++ names.map(RegistrySubject.pinned(_, 1))
    subjects.map(RegistrySubject.validate).filter(_.isRight) shouldBe empty
  }

  it should "be accepted for a name that holds dots and more than a step of a path" in {
    Seq("...", "..a", "a..", ".ctx").map(RegistrySubject.validName).filter(_.isLeft) shouldBe empty
  }

  "Basic authentication" should "not show its password" in {
    SchemaRegistryAuth.BasicAuth("reader", "hunter2").toString shouldBe "BasicAuth(reader,***)"
  }
}

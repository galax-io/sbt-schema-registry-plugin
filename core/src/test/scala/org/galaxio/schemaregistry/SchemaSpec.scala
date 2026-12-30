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

  it should "write each character that Windows refuses as _xXX in the name of its file" in {
    fileName("a<b>c:d\"e|f?g*h") shouldBe "a_x3Cb_x3Ec_x3Ad_x22e_x7Cf_x3Fg_x2Ah-1.avsc"
  }

  it should "write as _x5F an underscore that would read as the start of such a code" in {
    Seq("a_x3Ab", "a_x3a", "a_X3A", "__x3A", "_x5Fx3A", "_x3_x3A", "a_x3:").map(fileName) shouldBe Seq(
      "a_x5Fx3Ab-1.avsc",
      "a_x5Fx3a-1.avsc",
      "a_x5FX3A-1.avsc",
      "__x5Fx3A-1.avsc",
      "_x5Fx5Fx3A-1.avsc",
      "_x3_x5Fx3A-1.avsc",
      "a_x3_x3A-1.avsc",
    )
  }

  it should "leave every other character of a name as it is" in {
    val names = Seq(
      "orders-value",
      "orders.v2 value",
      "caf\u00e9_(x)+[y]{z}!~#$&',;=@^`",
      ".ctx",
      "tax_xml",
      "a_x3",
      "a_xg0",
      "linux_x86-value",
      "app_x64-value",
      "a_x20",
      "100%",
    )

    names.map(fileName) shouldBe names.map(name => s"$name-1.avsc")
  }

  it should "write _x5F before every code that it writes itself, and before no other" in {
    val written = "22 2A 3A 3C 3E 3F 5F 7C 41 43 4C 4E 50 61 63 6C 6E 70".split(' ').toSeq
    val names   = written.flatMap(code => Seq(s"a_x$code", s"a_X${code.toLowerCase(java.util.Locale.ROOT)}"))
    val others  = (0 to 255).map(code => f"$code%02X").filterNot(code => written.exists(_.equalsIgnoreCase(code)))

    names.map(fileName) shouldBe names.map(name => s"a_x5F${name.drop(2)}-1.avsc")
    others.map(code => fileName(s"a_x$code")) shouldBe others.map(code => s"a_x$code-1.avsc")
  }

  it should "keep its file from being taken for a Windows device" in {
    Seq("nul.value", "con.x", "COM1.a", "con .x", "lpt\u00b9.a", "Prn.x", "aux.x").map(fileName) shouldBe Seq(
      "_x6Eul.value-1.avsc",
      "_x63on.x-1.avsc",
      "_x43OM1.a-1.avsc",
      "_x63on .x-1.avsc",
      "_x6Cpt\u00b9.a-1.avsc",
      "_x50rn.x-1.avsc",
      "_x61ux.x-1.avsc",
    )
  }

  it should "count the last port of each kind and the superscript digits as devices" in {
    Seq("com9.x", "lpt9.x", "com\u00b2.x", "com\u00b3.x").map(fileName) shouldBe
      Seq("_x63om9.x-1.avsc", "_x6Cpt9.x-1.avsc", "_x63om\u00b2.x-1.avsc", "_x63om\u00b3.x-1.avsc")
  }

  it should "leave a name that only looks like a device as it is" in {
    val names = Seq("console", "console.x", "nul", "aux-value", "com0.x", "a.nul", " nul.x")

    names.map(fileName) shouldBe names.map(name => s"$name-1.avsc")
  }

  it should "give different names different files, also a name written like the encoding of another" in {
    val names = Seq("a:b", "a_x3Ab", "a_x5Fx3Ab", "a:", "a_x3a", "con.x", "_x63on.x", "_x5Fx63on.x", "a_b", "a<b", "a>b")

    names.map(fileName(_).toLowerCase(java.util.Locale.ROOT)).distinct should have size names.size.toLong
  }

  it should "keep names apart whatever codes they spell, also where case is ignored" in {
    val letters = Seq("_", "x", "X", "3", "A", ":")
    val names   = Iterator.iterate(Seq(""))(shorter => shorter.flatMap(name => letters.map(name + _))).slice(1, 8).flatten.toSeq
    val lower   = (name: String) => name.toLowerCase(java.util.Locale.ROOT)

    names.map(name => lower(fileName(name))).distinct.size shouldBe names.map(lower).distinct.size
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

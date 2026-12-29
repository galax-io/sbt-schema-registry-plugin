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

  "Basic authentication" should "not show its password" in {
    SchemaRegistryAuth.BasicAuth("reader", "hunter2").toString shouldBe "BasicAuth(reader,***)"
  }
}

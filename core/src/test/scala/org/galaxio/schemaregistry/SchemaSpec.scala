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
}

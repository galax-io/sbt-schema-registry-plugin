package org.galaxio.schemaregistry
package confluent

import org.scalatest.EitherValues
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class ConfluentParserSpec extends AnyFlatSpec with Matchers with EitherValues {

  private def schema(kind: SchemaKind): Schema = Schema("a", 0, kind, "{}", Seq.empty)

  private final case class Linked(kind: SchemaKind, referredAs: String, unresolved: String, money: String, line: String)

  private val linked = Seq(
    Linked(
      SchemaKind.Avro,
      "it.Money",
      "it.Money",
      """{"type":"record","name":"Money","namespace":"it","fields":[{"name":"amount","type":"long"}]}""",
      """{"type":"record","name":"Line","namespace":"it","fields":[{"name":"price","type":"it.Money"}]}""",
    ),
    Linked(
      SchemaKind.Protobuf,
      "money.proto",
      "Money",
      """syntax = "proto3"; package it; message Money { int64 amount = 1; }""",
      """syntax = "proto3"; package it; import "money.proto"; message Line { Money price = 1; }""",
    ),
    Linked(
      SchemaKind.Json,
      "money.json",
      "money.json",
      """{"type":"object","properties":{"amount":{"type":"integer"}}}""",
      """{"type":"object","properties":{"price":{"$ref":"money.json"}}}""",
    ),
  )

  "A schema of each format" should "parse with what it refers to" in {
    linked.foreach { of =>
      val money = Schema("money", 0, of.kind, of.money, Seq.empty)
      val line  = Schema("line", 0, of.kind, of.line, Seq(Reference(of.referredAs, "money", 0)))

      withClue(of.kind)(ConfluentParser().parse(line, Map(money.key -> money)) shouldBe Right(()))
    }
  }

  it should "not parse when what it names is not given" in {
    linked.foreach { of =>
      val alone = Schema("line", 0, of.kind, of.line, Seq.empty)

      withClue(of.kind)(ConfluentParser().parse(alone, Map.empty).left.value should include(of.unresolved))
    }
  }

  "A format whose provider is not on the classpath" should "be answered with the line that adds it" in {
    val parser = new ConfluentParser(_ => None)

    Seq(SchemaKind.Protobuf -> "kafka-protobuf-provider", SchemaKind.Json -> "kafka-json-schema-provider").foreach {
      (kind, artifact) =>
        val line = s"""libraryDependencies \\+= "io.confluent" % "$artifact" % "\\d+(\\.\\d+)+" to project/plugins.sbt"""

        parser.parse(schema(kind), Map.empty).left.value should include regex line
    }
  }
}

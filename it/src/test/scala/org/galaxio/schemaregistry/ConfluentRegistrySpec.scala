package org.galaxio.schemaregistry

import org.galaxio.schemaregistry.confluent.{ClientSettings, ConfluentRegistry}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import org.scalatest.{BeforeAndAfterAll, EitherValues}

import scala.concurrent.duration.*
import scala.util.Using

class ConfluentRegistrySpec extends AnyFlatSpec with Matchers with EitherValues with BeforeAndAfterAll {

  private val leaf = "confluent-registry-leaf"
  private val root = "confluent-registry-root"
  private val avro = "confluent-registry-avro"

  private lazy val registry =
    ConfluentRegistry(ClientSettings.from(Seq(RegistryStack.url), None, Map.empty, 30.seconds).value)

  override protected def beforeAll(): Unit = {
    RegistryStack.register(leaf, "PROTOBUF", "syntax = \"proto3\";\npackage it;\nmessage Leaf { string value = 1; }\n")
    RegistryStack.register(
      avro,
      "AVRO",
      """{"type":"record","name":"Plain","namespace":"it","fields":[{"name":"a","type":"string"}]}""",
    )
    RegistryStack.register(root, "PROTOBUF", "syntax = \"proto3\";\npackage it;\nmessage Root { string name = 1; }\n")
    RegistryStack.register(
      root,
      "PROTOBUF",
      "syntax = \"proto3\";\npackage it;\nimport \"leaf.proto\";\nmessage Root { string name = 1; Leaf leaf = 2; }\n",
      ("leaf.proto", leaf, 1),
    )
  }

  override protected def afterAll(): Unit = registry.close()

  "ConfluentRegistry" should "read a pinned version with its type and body" in {
    val schema = registry.version(avro, 1).value

    schema.key shouldBe SubjectVersion(avro, 1)
    schema.kind shouldBe SchemaKind.Avro
    schema.body should include("\"name\":\"Plain\"")
    schema.references shouldBe empty
  }

  it should "read the latest version with the schemas it refers to" in {
    val schema = registry.latest(root).value

    schema.version shouldBe 2
    schema.kind shouldBe SchemaKind.Protobuf
    schema.references shouldBe Seq(Reference("leaf.proto", leaf, 1))
  }

  it should "list the names of the subjects" in {
    registry.subjects().value should contain allOf (avro, leaf, root)
  }

  it should "report a subject the registry does not have as a permanent failure" in {
    registry.version("confluent-registry-none", 1).left.value shouldBe a[RegistryError.Permanent]
  }

  it should "star a password that the registry repeats in its message" in {
    val missing  = "confluent-registry-secret"
    val login    = Some(SchemaRegistryAuth.BasicAuth("reader", missing))
    val settings = ClientSettings.from(Seq(RegistryStack.url), login, Map.empty, 30.seconds).value

    val error = Using.resource(ConfluentRegistry(settings))(_.version(missing, 1)).left.value

    (error.message should not).include(missing)
    error.message should include("***")
  }
}

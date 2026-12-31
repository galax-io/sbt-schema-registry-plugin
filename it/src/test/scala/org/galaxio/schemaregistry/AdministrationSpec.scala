package org.galaxio.schemaregistry

import org.galaxio.schemaregistry.confluent.{ClientSettings, ConfluentRegistry}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import org.scalatest.{BeforeAndAfterAll, EitherValues}

import scala.concurrent.duration.*
import scala.util.Using

class AdministrationSpec extends AnyFlatSpec with Matchers with EitherValues with BeforeAndAfterAll {

  private val subject = "administration-note"

  private lazy val registry =
    ConfluentRegistry(ClientSettings.from(Seq(RegistryStack.url), None, Map.empty, 30.seconds).value)

  override protected def beforeAll(): Unit =
    RegistryStack.register(
      subject,
      "AVRO",
      """{"type":"record","name":"Note","namespace":"it","fields":[{"name":"a","type":"string"}]}""",
    )

  override protected def afterAll(): Unit = registry.close()

  "The registry" should "name the versions of a subject, and none for one it does not have" in {
    registry.versions(subject, deleted = false).value shouldBe Seq(1)
    registry.versions("administration-none", deleted = false).value shouldBe empty
    registry.versions("administration-none", deleted = true).value shouldBe empty
  }

  it should "tell the level of the registry and none for a subject without one" in {
    registry.level(None).value shouldBe Some("BACKWARD")
    registry.level(Some(subject)).value shouldBe None
    registry.level(Some("administration-none")).value shouldBe None
  }

  it should "name the subjects of a context in the address as build.sbt writes them" in {
    RegistryStack.register(
      ":.administration:administration-scoped",
      "AVRO",
      """{"type":"record","name":"Scoped","namespace":"it","fields":[{"name":"a","type":"string"}]}""",
    )
    val settings = ClientSettings.from(Seq(s"${RegistryStack.url}/contexts/.administration"), None, Map.empty, 30.seconds).value

    Using.resource(ConfluentRegistry(settings))(_.subjects()).value shouldBe Seq("administration-scoped")
    registry.subjects().value should contain(":.administration:administration-scoped")
  }
}

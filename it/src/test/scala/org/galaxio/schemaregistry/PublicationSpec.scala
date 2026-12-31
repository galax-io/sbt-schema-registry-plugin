package org.galaxio.schemaregistry

import org.galaxio.schemaregistry.confluent.{ClientSettings, ConfluentRegistry}
import org.scalatest.EitherValues
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.net.ServerSocket
import java.nio.file.Path
import scala.concurrent.duration.*
import scala.util.Using

class PublicationSpec extends AnyFlatSpec with Matchers with EitherValues {

  private final case class Format(kind: SchemaKind, reference: String => String, money: String, line: String, order: String)

  private val avro = Format(
    SchemaKind.Avro,
    name => s"it.${name.capitalize}",
    """{"type":"record","name":"Money","namespace":"it","fields":[{"name":"amount","type":"long"}]}""",
    """{"type":"record","name":"Line","namespace":"it","fields":[{"name":"price","type":"it.Money"}]}""",
    """{"type":"record","name":"Order","namespace":"it","fields":[{"name":"line","type":"it.Line"}]}""",
  )

  private val protobuf = Format(
    SchemaKind.Protobuf,
    name => s"$name.proto",
    "syntax = \"proto3\";\npackage it;\nmessage Money { int64 amount = 1; }\n",
    "syntax = \"proto3\";\npackage it;\nimport \"money.proto\";\nmessage Line { Money price = 1; }\n",
    "syntax = \"proto3\";\npackage it;\nimport \"line.proto\";\nmessage Order { Line line = 1; }\n",
  )

  private val json = Format(
    SchemaKind.Json,
    name => s"$name.json",
    """{"type":"object","title":"Money","properties":{"amount":{"type":"integer"}}}""",
    """{"type":"object","title":"Line","properties":{"price":{"$ref":"money.json"}}}""",
    """{"type":"object","title":"Order","properties":{"line":{"$ref":"line.json"}}}""",
  )

  private def plan(format: Format, prefix: String): Seq[Planned] = {
    def planned(name: String, body: String, to: String*): Planned =
      Planned(
        s"$prefix-$name",
        Path.of(s"$name.${format.kind.extension}"),
        format.kind,
        body,
        to.map(other => PlannedReference.Sibling(format.reference(other), s"$prefix-$other")),
        normalize = false,
      )

    Seq(planned("money", format.money), planned("line", format.line, "money"), planned("order", format.order, "line"))
  }

  private def publishing[A](url: String)(use: PublishingRegistry => A): A = {
    val settings = ClientSettings.from(Seq(url), None, Map.empty, 30.seconds).value
    Using.resource(RetryingPublishingRegistry(ConfluentRegistry(settings), 3, 1.minute, Timer.system))(use)
  }

  private def published(url: String, format: Format, prefix: String): Seq[String] =
    publishing(url) { registry =>
      val report = Publication.register(plan(format, prefix), registry)
      report.problems shouldBe empty

      registry.latest(s"$prefix-line").value.references shouldBe Seq(Reference(format.reference("money"), s"$prefix-money", 1))
      registry.latest(s"$prefix-order").value.references shouldBe Seq(Reference(format.reference("line"), s"$prefix-line", 1))
      Publication.register(plan(format, prefix), registry) shouldBe report
      report.done.map(_.replaceAll("id \\d+", "id"))
    }

  "Publication" should "register linked schemas of every format, each with the versions of its siblings" in {
    Seq(avro, protobuf, json).foreach { format =>
      val prefix = s"publication-${format.kind.extension}"

      published(RegistryStack.url, format, prefix) shouldBe
        Seq(s"$prefix-money: version 1, id", s"$prefix-line: version 1, id", s"$prefix-order: version 1, id")
    }
  }

  it should "do the same with a registry that names no version on a write" in {
    Seq(avro, protobuf, json).foreach { format =>
      val prefix = s"publication-older-${format.kind.extension}"

      published(RegistryStack.older, format, prefix) shouldBe
        Seq(s"$prefix-money: version 1, id", s"$prefix-line: version 1, id", s"$prefix-order: id")
    }
  }

  it should "write through the next address when one takes the connection and never answers" in {
    Using.resource(ServerSocket(0)) { silent =>
      val urls     = Seq(s"http://127.0.0.1:${silent.getLocalPort}", RegistryStack.url)
      val settings = ClientSettings.from(urls, None, Map.empty, 8.seconds).value
      val draft    = Draft(SchemaKind.Avro, avro.money, Seq.empty, normalize = false)

      Using.resource(RetryingPublishingRegistry(ConfluentRegistry(settings), 3, 8.seconds, Timer.system)) { registry =>
        registry.register("publication-silent-first", draft).value.version shouldBe Some(1)
      }
    }
  }

  it should "tell why a schema cannot follow the versions of its subject, and refuse to write it" in {
    def record(of: String): Draft = {
      val body = s"""{"type":"record","name":"Changed","fields":[{"name":"value","type":"$of"}]}"""
      Draft(SchemaKind.Avro, body, Seq.empty, normalize = false)
    }

    publishing(RegistryStack.url) { registry =>
      registry.register("publication-changed", record("long")).value.version shouldBe Some(1)

      registry.check("publication-changed", record("string")).value should not be empty
      registry.register("publication-changed", record("string")).left.value shouldBe a[RegistryError.Permanent]
    }
  }
}

package org.galaxio.schemaregistry

import org.scalatest.EitherValues
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.concurrent.duration.*

class PublishSpec extends AnyFlatSpec with Matchers with EitherValues with TempFolder {

  private def config(
      registrations: Seq[SchemaRegistration] = Seq.empty,
      urls: Seq[String] = Seq("http://localhost:1"),
      timeout: FiniteDuration = 1.second,
      retries: Int = 0,
  ): PublishConfig = PublishConfig(urls, registrations, normalize = false, timeout, None, Map.empty, retries)

  private def one: Seq[SchemaRegistration] = Seq(SchemaRegistration("a", write("a.avsc", "{}").toFile))

  "Publish" should "name the setting that is wrong before anything else" in {
    Publish.register(config(one, retries = 11)).left.value should include("schemaRegistryRetries")
    Publish.register(config(one, timeout = Duration.Zero)).left.value should include("schemaRegistryTimeout")
    Publish.register(config(one, urls = Seq.empty)).left.value shouldBe "schemaRegistryUrls is empty"
    Publish.register(config(one, urls = Seq("http://a\nb"))).left.value should include("control character")
  }

  it should "tell every mistake of the registrations without asking the registry" in {
    val gone = Seq(SchemaRegistration("gone", folder.resolve("gone.avsc").toFile), SchemaRegistration("..", folder.toFile))

    val refused = Publish.register(config(gone)).left.value

    refused should (include("gone.avsc") and include("not a subject name"))
    refused should not include "registering"
  }

  it should "warn about an empty list and need no address for it" in {
    Publish.register(config(urls = Seq.empty)).value shouldBe
      PublicationReport(Seq.empty, Seq("the list of registrations is empty"), Seq.empty)
  }

  "A configuration" should "show no password" in {
    val secret = PublishConfig(
      Seq("http://al:pw-in-address@localhost:1"),
      Seq.empty,
      normalize = false,
      1.second,
      Some(SchemaRegistryAuth.BasicAuth("al", "pw-of-auth")),
      Map("basic.auth.user.info" -> "al:pw-in-property"),
      0,
    )

    secret.toString should (not include "pw-in-address" and not include "pw-of-auth" and not include "pw-in-property")
  }
}

package org.galaxio.schemaregistry

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.concurrent.duration.*

class RegistryAccessSpec extends AnyFlatSpec with Matchers {

  "How a build reaches its registry" should "be written without any of its secrets" in {
    val shown = RegistryAccess(
      Seq("http://reader:in-the-address@registry:8081"),
      1.second,
      Some(SchemaRegistryAuth.BearerToken("in-the-auth")),
      Map("schema.registry.ssl.keystore.password" -> "in-a-property"),
      3,
    ).toString

    Seq("in-the-address", "in-the-auth", "in-a-property").filter(shown.contains) shouldBe empty
    shown should include("registry:8081")
  }
}

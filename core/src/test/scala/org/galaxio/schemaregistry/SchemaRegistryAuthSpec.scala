package org.galaxio.schemaregistry

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class SchemaRegistryAuthSpec extends AnyFlatSpec with Matchers {

  "An authentication" should "show no password, token or client secret" in {
    SchemaRegistryAuth.BasicAuth("reader", "hunter2").toString shouldBe "BasicAuth(reader,***)"
    SchemaRegistryAuth.BearerToken("jwt-value").toString shouldBe "BearerToken(***)"
    SchemaRegistryAuth
      .OAuth("https://idp.example/token", "build", "client-shh", scope = Some("s"))
      .toString shouldBe "OAuth(https://idp.example/token,build,***,Some(s),None,None)"
  }

  it should "show a token address without the login in it" in {
    SchemaRegistryAuth
      .OAuth("https://me:word@idp.example/token", "build", "client-shh")
      .toString should startWith("OAuth(https://***@idp.example/token,build,***")
  }
}

package org.galaxio.avro

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class SchemaRegistryAuthSpec extends AnyFlatSpec with Matchers {

  private val TestUsername        = "sr-user"
  private val TestPassword        = "s3cr3t p@ss"
  private val AlternativePassword = "different-pw"

  "SchemaRegistryAuth.BasicAuth" should "preserve original username and password for standard, empty, whitespace, and special-char values" in {
    val samples = Seq(
      "plain-password",
      "",
      "  leading and trailing  ",
      TestPassword,
      "p:a/s?s#&%+=~!",
    )

    samples.foreach { pw =>
      val auth = SchemaRegistryAuth.BasicAuth(TestUsername, pw)
      auth.username shouldBe TestUsername
      auth.password shouldBe pw
    }
  }

  it should "preserve copy semantics with original password values" in {
    val original = SchemaRegistryAuth.BasicAuth(TestUsername, TestPassword)
    val copied   = original.copy(password = AlternativePassword)

    copied.username shouldBe TestUsername
    copied.password shouldBe AlternativePassword
    original.password shouldBe TestPassword
  }

  it should "preserve equality and hashCode based on original credentials" in {
    val first  = SchemaRegistryAuth.BasicAuth(TestUsername, TestPassword)
    val same   = SchemaRegistryAuth.BasicAuth(TestUsername, TestPassword)
    val diffPw = SchemaRegistryAuth.BasicAuth(TestUsername, AlternativePassword)
    val empty  = SchemaRegistryAuth.BasicAuth(TestUsername, "")

    first shouldBe same
    first.hashCode shouldBe same.hashCode
    first should not be diffPw
    first should not be empty
  }

  it should "preserve pattern matching via unapply" in {
    val auth: SchemaRegistryAuth = SchemaRegistryAuth.BasicAuth(TestUsername, TestPassword)

    auth match {
      case SchemaRegistryAuth.BasicAuth(u, p) =>
        u shouldBe TestUsername
        p shouldBe TestPassword
    }
  }

  it should "mask password with *** in toString and omit the password" in {
    val auth   = SchemaRegistryAuth.BasicAuth(TestUsername, TestPassword)
    val output = auth.toString

    output shouldBe s"BasicAuth($TestUsername,***)"
    output should not include TestPassword
    output should not include "s3cr3t"
  }

  it should "mask empty password with the same *** mask in toString" in {
    val auth = SchemaRegistryAuth.BasicAuth(TestUsername, "")

    auth.toString shouldBe s"BasicAuth($TestUsername,***)"
  }

  it should "produce identical toString for different passwords with the same username including empty" in {
    val withPassword = SchemaRegistryAuth.BasicAuth(TestUsername, TestPassword)
    val withEmpty    = SchemaRegistryAuth.BasicAuth(TestUsername, "")
    val withOther    = SchemaRegistryAuth.BasicAuth(TestUsername, AlternativePassword)

    withPassword.toString shouldBe withEmpty.toString
    withEmpty.toString shouldBe withOther.toString
  }
}

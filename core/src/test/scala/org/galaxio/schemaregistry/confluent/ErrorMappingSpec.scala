package org.galaxio.schemaregistry
package confluent

import com.fasterxml.jackson.core.{JsonParseException, JsonParser}
import io.confluent.kafka.schemaregistry.client.rest.entities.{Schema as RestSchema, SchemaReference}
import io.confluent.kafka.schemaregistry.client.rest.exceptions.RestClientException
import org.apache.hc.core5.http.NoHttpResponseException
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.io.EOFException
import java.io.IOException
import java.net.{ConnectException, MalformedURLException, SocketException, SocketTimeoutException, UnknownHostException}
import javax.net.ssl.{SSLHandshakeException, SSLPeerUnverifiedException}

class ErrorMappingSpec extends AnyFlatSpec with Matchers {

  private def answered(status: Int) = new RestClientException(s"status $status", status, status * 100 + 1)

  "A failure of the network or of the server" should "be worth another attempt" in {
    val causes = Seq(
      new SocketException("reset"),
      new ConnectException("refused"),
      new SocketTimeoutException("read timed out"),
      new UnknownHostException("registry"),
      new EOFException(),
      new NoHttpResponseException("no response"),
      answered(429),
      answered(500),
      answered(503),
    )

    causes.foreach { cause =>
      withClue(cause) { ConfluentRegistry.error("reading a", cause) shouldBe a[RegistryError.Transient] }
    }
  }

  "A failure another attempt would repeat" should "be permanent" in {
    val causes = Seq(
      answered(401),
      answered(404),
      answered(409),
      new SSLHandshakeException("no certification path"),
      new SSLPeerUnverifiedException("wrong host"),
      new MalformedURLException("no protocol"),
      new JsonParseException(null: JsonParser, "Unrecognized token"),
    )

    causes.foreach { cause =>
      withClue(cause) { ConfluentRegistry.error("reading a", cause) shouldBe a[RegistryError.Permanent] }
    }
  }

  "An answer to a write that cannot be read" should "be worth another attempt, which looks the schema up" in {
    val cut = new JsonParseException(null: JsonParser, "Unexpected end-of-input within/between Object entries")

    ConfluentRegistry.writeError("registering a", cut) shouldBe a[RegistryError.Transient]
    ConfluentRegistry.writeError("registering a", IOException("Premature EOF")) shouldBe a[RegistryError.Transient]
    ConfluentRegistry.writeError("registering a", answered(409)) shouldBe a[RegistryError.Permanent]
    ConfluentRegistry.writeError("registering a", new SSLHandshakeException("no certification path")) shouldBe
      a[RegistryError.Permanent]
  }

  "The text of a failure" should "say what was asked and what went wrong" in {
    ConfluentRegistry.error("reading a", answered(404)).message should (include("reading a") and include("status 404"))
  }

  "The text of an error" should "hold no secret" in {
    val error = ConfluentRegistry.error("reading", IOException("cannot reach al:pw-word"), _.replace("pw-word", "***"))

    error.message shouldBe "reading failed: IOException: cannot reach al:***"
  }

  "An answer without a subject, a version or a schema" should "be an error, not an exception" in {
    def answer(subject: String, version: Integer, body: String, references: java.util.List[SchemaReference]) =
      new RestSchema(subject, version, Integer.valueOf(1), "AVRO", references, body)

    val none    = java.util.Collections.emptyList[SchemaReference]()
    val answers = Seq(
      None.orNull,
      answer(None.orNull, 1, "{}", none),
      answer("s", None.orNull, "{}", none),
      answer("s", 1, None.orNull, none),
      answer("s", 1, "{}", java.util.Collections.singletonList(None.orNull)),
      answer("s", 1, "{}", java.util.Collections.singletonList(new SchemaReference("n", None.orNull, Integer.valueOf(1)))),
    )

    answers.map(ConfluentRegistry.toSchema).foreach {
      case Left(RegistryError.Permanent(message, _)) => message should include("incomplete")
      case other                                     => fail(s"not a permanent error: $other")
    }
    Seq(None.orNull, java.util.Arrays.asList("orders", None.orNull)).foreach { subjects =>
      ConfluentRegistry.toSubjects(subjects).left.map(_.message) shouldBe Left("the registry gave an incomplete answer")
    }
  }
}

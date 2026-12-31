package org.galaxio.schemaregistry
package confluent

import com.sun.net.httpserver.HttpServer
import io.confluent.kafka.schemaregistry.client.rest.entities.Schema as RestSchema
import io.confluent.kafka.schemaregistry.client.rest.entities.requests.RegisterSchemaResponse
import io.confluent.kafka.schemaregistry.client.rest.exceptions.RestClientException
import org.scalatest.EitherValues
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.io.IOException
import java.net.{InetSocketAddress, ServerSocket}
import java.nio.charset.StandardCharsets.UTF_8
import scala.concurrent.duration.*
import scala.util.Using

class ConfluentRegistrySpec extends AnyFlatSpec with Matchers with EitherValues {

  private def answer(version: Option[Int]): RegisterSchemaResponse = {
    val response = new RegisterSchemaResponse(7)
    version.foreach(number => response.setVersion(Integer.valueOf(number)))
    response
  }

  private def chain(cause: Throwable): Seq[Throwable] = cause +: Option(cause.getCause).toSeq.flatMap(chain)

  "An answer to a write" should "give the id and the version, when the registry names one" in {
    ConfluentRegistry.toRegistered(answer(Some(3))).value shouldBe Registered(7, Some(3))
    ConfluentRegistry.toRegistered(answer(None)).value shouldBe Registered(7, None)
  }

  "An answer to a lookup" should "give the id and the version of the schema found" in {
    val found = new RestSchema("a", Integer.valueOf(3), Integer.valueOf(7), "AVRO", java.util.Collections.emptyList(), "{}")

    ConfluentRegistry.toFound(found).value shouldBe Found.Version(7, 3)
  }

  "A lookup that finds nothing" should "tell a subject the registry does not have from a schema it does not have" in {
    def refused(status: Int, code: Int) = new RestClientException("not found", status, code)

    ConfluentRegistry.absent(refused(404, 40401)) shouldBe Some(Found.NoSubject)
    ConfluentRegistry.absent(refused(404, 40403)) shouldBe Some(Found.Unregistered)
    ConfluentRegistry.absent(refused(404, 404)) shouldBe None
    ConfluentRegistry.absent(refused(500, 50001)) shouldBe None
    ConfluentRegistry.absent(new IOException("reset")) shouldBe None
  }

  "The cause of an error" should "keep its trace and the causes behind it, and hold no secret" in {
    val failure = new IOException("cannot reach al:pw-word", new IllegalStateException("pw-word was refused"))

    val error = ConfluentRegistry.error("registering a", failure, _.replace("pw-word", "***"))

    val causes = error.cause.toSeq.flatMap(chain)
    causes.map(_.toString) shouldBe Seq(
      "java.lang.RuntimeException: java.io.IOException: cannot reach al:***",
      "java.lang.RuntimeException: java.lang.IllegalStateException: *** was refused",
    )
    causes.map(_.getStackTrace.toSeq) shouldBe chain(failure).map(_.getStackTrace.toSeq)
    error.message should not include "pw-word"
  }

  private def answeringWith[A](answer: String)(use: ConfluentRegistry => A): A =
    Using.resource(ServerSocket(0)) { server =>
      val serving  = Thread(() =>
        Using.resource(server.accept()) { asked =>
          val _ = asked.getInputStream.read(new Array[Byte](65536))
          asked.getOutputStream.write(answer.getBytes(UTF_8))
          asked.getOutputStream.flush()
        },
      )
      serving.start()
      val address  = s"http://127.0.0.1:${server.getLocalPort}"
      val settings = ClientSettings.from(Seq(address), None, Map.empty, 5.seconds).value
      Using.resource(ConfluentRegistry(settings))(use)
    }

  "A write whose answer is cut off" should "be one that another attempt looks up" in {
    val cut = Seq(
      "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n20\r\n{\"id\":",
      "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n{\"id\":",
    )

    cut.foreach { answer =>
      val draft = Draft(SchemaKind.Avro, "\"string\"", Seq.empty, normalize = false)

      withClue(answer) {
        answeringWith(answer)(_.register("a", draft)).left.value shouldBe a[RegistryError.Transient]
      }
    }
  }

  "The token address of OAuth" should "be added to Kafka's list once, beside what is already there" in {
    val allowed  = "org.apache.kafka.sasl.oauthbearer.allowed.urls"
    val before   = sys.props.get(allowed)
    val token    = "http://127.0.0.1:1/token"
    val auth     = Some(SchemaRegistryAuth.OAuth(token, "build", "client-shh"))
    val settings = ClientSettings.from(Seq("http://127.0.0.1:1"), auth, Map.empty, 1.second).value

    sys.props.update(allowed, "https://other.example/token")
    try {
      ConfluentRegistry.opened(settings).value.close()
      ConfluentRegistry.opened(settings).value.close()

      sys.props.get(allowed) shouldBe Some(s"https://other.example/token,$token")
    } finally before.fold(sys.props.remove(allowed))(sys.props.put(allowed, _)): Unit
  }

  "A refusal that says something is not there" should "be told from a failure" in {
    def refused(code: Int) = new RestClientException("no", 404, code)

    ConfluentRegistry.noSuchSubject(refused(40401)) shouldBe true
    ConfluentRegistry.noSuchSubject(refused(40402)) shouldBe false
    ConfluentRegistry.noLevel(refused(40408)) shouldBe true
    ConfluentRegistry.noLevel(refused(40401)) shouldBe true
    ConfluentRegistry.noLevel(new IOException("cut off")) shouldBe false
  }

  "A token that was issued to the client" should "be in no message of a refusal that repeats it" in {
    val echo = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    echo.createContext(
      "/",
      exchange => {
        val token = exchange.getRequestHeaders.getFirst("Authorization").stripPrefix("Bearer ")
        val body  = s"""{"error_code":401,"message":"refused: $token"}""".getBytes(UTF_8)
        exchange.getResponseHeaders.add("Content-Type", "application/vnd.schemaregistry.v1+json")
        exchange.sendResponseHeaders(401, body.length.toLong)
        exchange.getResponseBody.write(body)
        exchange.close()
      },
    )
    echo.start()

    try {
      val provider = Map(
        "bearer.auth.credentials.source"    -> "CUSTOM",
        "bearer.auth.custom.provider.class" -> classOf[IssuingProvider].getName,
        "ssl.keystore.password"             -> "que",
      )
      val settings =
        ClientSettings.from(Seq(s"http://127.0.0.1:${echo.getAddress.getPort}"), None, provider, 5.seconds).value

      Using.resource(ConfluentRegistry.opened(settings).value) { registry =>
        val refusal = registry.latest("orders").left.value
        val causes  = Iterator.iterate(refusal.cause.orNull)(_.getCause).takeWhile(Option(_).isDefined).map(_.getMessage)

        refusal.message should include("refused: ***")
        (refusal.message +: causes.toSeq).filter(_.contains(IssuingProvider.token)) shouldBe empty
      }
    } finally echo.stop(0)
  }

  "A write to an address that takes no connection" should "go on to the next one at once" in {
    val up   = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    up.createContext(
      "/",
      exchange => {
        val body = """{"compatibility":"FULL"}""".getBytes(UTF_8)
        exchange.getResponseHeaders.add("Content-Type", "application/vnd.schemaregistry.v1+json")
        exchange.sendResponseHeaders(200, body.length.toLong)
        exchange.getResponseBody.write(body)
        exchange.close()
      },
    )
    up.start()
    val down = Using.resource(ServerSocket(0))(_.getLocalPort)

    try {
      val addresses = Seq(s"http://127.0.0.1:$down/", s"http://127.0.0.1:${up.getAddress.getPort}/")
      val settings  = ClientSettings.from(addresses, None, Map.empty, 5.seconds).value

      Using.resource(ConfluentRegistry.opened(settings).value)(
        _.setLevel(Some("a"), CompatibilityLevel.Full).value shouldBe (),
      )
    } finally up.stop(0)
  }

  "An answer that names no number among its versions" should "be incomplete" in {
    val answer = java.util.Arrays.asList[Integer](Integer.valueOf(1), None.orNull)

    ConfluentRegistry.toVersions(answer).left.value.message should include("incomplete")
  }

  "A read for looking after a registry that fails" should "say what was being read" in {
    val down     = Using.resource(ServerSocket(0))(_.getLocalPort)
    val settings = ClientSettings.from(Seq(s"http://127.0.0.1:$down"), None, Map.empty, 5.seconds).value

    Using.resource(ConfluentRegistry.opened(settings).value) { registry =>
      registry.versions("orders", deleted = false).left.value.message should startWith("listing the versions of orders failed")
      registry.level(Some("orders")).left.value.message should startWith("reading a compatibility level failed")
    }
  }
}

import com.sun.net.httpserver.{HttpExchange, HttpServer}

import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets.UTF_8
import java.util.Base64
import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*

/** An OAuth token endpoint: it gives the client `build` with the secret `s3cret` a token and records what it was asked. A
  * refusal repeats the secret it was given, as a careless server might.
  */
object TokenServer {

  val secret = "s3cret"

  private def encoded(text: String): String = Base64.getUrlEncoder.withoutPadding.encodeToString(text.getBytes(UTF_8))

  /** The token it gives: a JWT that is good for an hour. */
  val token: String = {
    val now = System.currentTimeMillis() / 1000
    Seq(
      """{"alg":"RS256","typ":"JWT"}""",
      s"""{"sub":"build","scope":"schema-registry","iat":$now,"exp":${now + 3600}}""",
      "unsigned",
    ).map(encoded).mkString(".")
  }

  private val forms = new ConcurrentLinkedQueue[String]

  private lazy val server: HttpServer = {
    val started = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
    started.createContext(
      "/",
      (exchange: HttpExchange) =>
        try answer(exchange)
        finally exchange.close(),
    )
    started.start()
    started
  }

  lazy val url: String = s"http://127.0.0.1:${server.getAddress.getPort}/token"

  /** The bodies of the requests since the last `reset`. */
  def requests: Seq[String] = forms.asScala.toSeq

  def reset(): Unit = forms.clear()

  private def answer(exchange: HttpExchange): Unit = {
    forms.add(new String(exchange.getRequestBody.readAllBytes(), UTF_8))
    val login = Option(exchange.getRequestHeaders.getFirst("Authorization"))
      .map(header => new String(Base64.getDecoder.decode(header.stripPrefix("Basic ")), UTF_8))
      .getOrElse("")

    if (login == s"build:$secret") reply(exchange, 200, s"""{"access_token":"$token","token_type":"Bearer","expires_in":3600}""")
    else reply(exchange, 401, s"""{"error":"invalid_client","error_description":"wrong login $login"}""")
  }

  private def reply(exchange: HttpExchange, status: Int, body: String): Unit = {
    val bytes = body.getBytes(UTF_8)
    exchange.getResponseHeaders.add("Content-Type", "application/json")
    exchange.sendResponseHeaders(status, bytes.length.toLong)
    exchange.getResponseBody.write(bytes)
  }
}

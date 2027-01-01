import com.sun.net.httpserver.{HttpExchange, HttpServer, HttpsConfigurator, HttpsParameters, HttpsServer}

import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.net.{InetSocketAddress, URI}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}
import java.util.concurrent.{ConcurrentLinkedQueue, CountDownLatch, Executors, TimeUnit}
import javax.net.ssl.SSLContext
import scala.jdk.CollectionConverters.*
import scala.util.matching.Regex

/** A proxy in front of a real Schema Registry: it forwards every request and records its path. Over TLS it shows the
  * certificate of `tls`, and with `asksForCertificate` it refuses a client that shows none.
  */
final class RegistryProxy(target: String, tls: Option[SSLContext] = None, asksForCertificate: Boolean = false) {

  private val seen    = new ConcurrentLinkedQueue[String]
  private val asked   = new ConcurrentLinkedQueue[String]
  private val verbs   = new ConcurrentLinkedQueue[String]
  private val carried = new ConcurrentLinkedQueue[(String, String)]
  private def loopback = new InetSocketAddress("127.0.0.1", 0)

  private val fault   = new AtomicReference(Option.empty[RegistryProxy.Fault])
  private val forward = HttpClient.newHttpClient()
  private val workers = Executors.newCachedThreadPool { (work: Runnable) =>
    val thread = new Thread(work)
    thread.setDaemon(true)
    thread
  }
  private val secret  = new AtomicReference(Option.empty[String])
  private val echoing = new AtomicBoolean
  private val silent  = new CountDownLatch(1)
  private val running = new AtomicInteger
  private val highest = new AtomicInteger
  private val pause   = new AtomicInteger
  private val server  = tls.fold(HttpServer.create(loopback, 0)) { context =>
    val https = HttpsServer.create(loopback, 0)
    https.setHttpsConfigurator(new HttpsConfigurator(context) {
      override def configure(connection: HttpsParameters): Unit = {
        val parameters = getSSLContext.getDefaultSSLParameters
        parameters.setNeedClientAuth(asksForCertificate)
        connection.setSSLParameters(parameters)
      }
    })
    https
  }

  server.setExecutor(workers)
  server.createContext(
    "/",
    (exchange: HttpExchange) =>
      try answer(exchange)
      finally exchange.close(),
  )
  server.start()

  /** The address to use in place of the registry's. */
  val url: String =
    if (tls.isDefined) s"https://localhost:${server.getAddress.getPort}" else s"http://127.0.0.1:${server.getAddress.getPort}"

  /** The paths of the requests received since the last `reset`, without their query strings. */
  def requests: Seq[String] = seen.asScala.toSeq

  /** The same requests with their query strings. */
  def targets: Seq[String] = asked.asScala.toSeq

  /** The methods of the same requests. */
  def methods: Seq[String] = verbs.asScala.toSeq

  /** The values of a header in the requests since the last `reset`, one per request that has it. */
  def header(name: String): Seq[String] = carried.asScala.toSeq.collect { case (key, value) if key.equalsIgnoreCase(name) => value }

  def reset(): Unit = {
    seen.clear()
    asked.clear()
    verbs.clear()
    carried.clear()
    highest.set(0)
  }

  /** The most requests that were being answered at once since the last `reset`. */
  def mostAtOnce: Int = highest.get

  /** Holds every request for this long before it is answered, so that requests made together meet. */
  def delay(millis: Int): Unit = pause.set(millis)

  /** Answers the next `times` requests whose path matches with `status`. */
  def fail(path: String, status: Int, times: Int = Int.MaxValue): Unit =
    fault.set(Some(RegistryProxy.Fault(path.r, status, new AtomicInteger(times))))

  /** Forwards the next `times` requests whose path matches and answers `503` to them: the registry has done what was asked
    * and the answer is lost.
    */
  def loseAnswer(path: String, times: Int): Unit =
    fault.set(Some(RegistryProxy.Fault(path.r, RegistryProxy.Lost, new AtomicInteger(times))))

  /** Answers every request with `503` until `restore`, as a registry that is down. */
  def cut(): Unit = fail(".*", 503)

  def restore(): Unit = fault.set(None)

  /** Answers `401` to every request without this `Authorization` header. */
  def requireAuthorization(authorization: String): Unit = secret.set(Some(authorization))

  /** While `on`, answers `401` to every request and repeats the token it carried, as a careless registry might. */
  def repeatToken(on: Boolean): Unit = echoing.set(on)

  /** Takes requests and never answers them. */
  def mute(): Unit = fault.set(Some(RegistryProxy.Fault(".*".r, 0, new AtomicInteger(Int.MaxValue))))

  private def answer(exchange: HttpExchange): Unit = {
    val path = exchange.getRequestURI.getPath
    seen.add(path)
    asked.add(exchange.getRequestURI.toString)
    verbs.add(exchange.getRequestMethod)
    for {
      (name, values) <- exchange.getRequestHeaders.asScala
      value          <- values.asScala
    } carried.add(name -> value)
    highest.accumulateAndGet(running.incrementAndGet(), (most, now) => math.max(most, now))
    try {
      Thread.sleep(pause.get.toLong)
      respond(exchange, path)
    } finally {
      running.decrementAndGet()
      ()
    }
  }

  private def respond(exchange: HttpExchange, path: String): Unit =
    if (echoing.get) {
      val token = Option(exchange.getRequestHeaders.getFirst("Authorization")).fold("")(_.stripPrefix("Bearer "))
      reply(exchange, 401, s"""{"error_code":401,"message":"refused: $token"}""".getBytes(UTF_8))
    } else if (secret.get.exists(expected => !Option(exchange.getRequestHeaders.getFirst("Authorization")).contains(expected)))
      reply(exchange, 401, """{"error_code":401,"message":"Unauthorized"}""".getBytes(UTF_8))
    else
      fault.get.filter(broken => broken.path.matches(path) && broken.left.getAndDecrement() > 0) match {
        case Some(broken) if broken.status == 0                  => silent.await(1, TimeUnit.MINUTES)
        case Some(broken) if broken.status == RegistryProxy.Lost =>
          send(exchange)
          reply(exchange, 503, """{"error_code":503,"message":"the answer is lost"}""".getBytes(UTF_8))
        case Some(broken)                                        =>
          reply(exchange, broken.status, s"""{"error_code":${broken.status},"message":"injected"}""".getBytes(UTF_8))
        case None                               => relay(exchange)
      }

  private def reply(exchange: HttpExchange, status: Int, body: Array[Byte]): Unit = {
    exchange.getResponseHeaders.add("Content-Type", "application/vnd.schemaregistry.v1+json")
    exchange.sendResponseHeaders(status, body.length.toLong)
    exchange.getResponseBody.write(body)
  }

  private def relay(exchange: HttpExchange): Unit = {
    val response = send(exchange)
    reply(exchange, response.statusCode(), response.body())
  }

  private def send(exchange: HttpExchange): HttpResponse[Array[Byte]] = {
    val request  = HttpRequest
      .newBuilder(URI.create(target + exchange.getRequestURI.toString))
      .method(exchange.getRequestMethod, HttpRequest.BodyPublishers.ofByteArray(exchange.getRequestBody.readAllBytes()))
    for {
      name  <- Seq("Authorization", "Accept", "Content-Type")
      value <- Option(exchange.getRequestHeaders.getFirst(name))
    } request.header(name, value)
    forward.send(request.build(), HttpResponse.BodyHandlers.ofByteArray())
  }
}

object RegistryProxy {
  private val Lost = -1

  private final case class Fault(path: Regex, status: Int, left: AtomicInteger)
}

package org.galaxio.avro

import com.sun.net.httpserver.{HttpExchange, HttpHandler, HttpServer, HttpsConfigurator, HttpsParameters, HttpsServer}

import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.net.{InetSocketAddress, URI}
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import java.util.concurrent.{ConcurrentLinkedQueue, CountDownLatch, Executors, TimeUnit}
import javax.net.ssl.SSLContext
import scala.jdk.CollectionConverters._

/** An HTTP proxy in front of a real Schema Registry. It forwards every request, counts the requests, answers chosen ones with a
  * fault instead, can hold requests until a given number of them is in flight, and can be reached over TLS.
  */
final class RegistryProxy private (
    target: String,
    faults: List[RegistryProxy.Fault],
    gate: Option[RegistryProxy.Gate],
    tls: Option[RegistryProxy.Tls],
) extends AutoCloseable {

  private val workers  = Executors.newFixedThreadPool(RegistryProxy.Workers)
  private val seen     = new ConcurrentLinkedQueue[String]()
  private val inFlight = new AtomicInteger(0)
  private val highest  = new AtomicInteger(0)
  private val forward  = HttpClient.newHttpClient()
  private val server   = tls.fold(HttpServer.create(RegistryProxy.loopback, 0))(_.server(RegistryProxy.everyAddress))

  server.setExecutor(workers)
  server.createContext(
    "/",
    new HttpHandler {
      override def handle(exchange: HttpExchange): Unit = {
        val running = inFlight.incrementAndGet()
        highest.accumulateAndGet(running, (a: Int, b: Int) => math.max(a, b))
        try answer(exchange)
        finally {
          inFlight.decrementAndGet()
          exchange.close()
        }
      }
    },
  )
  server.start()

  /** Address of the proxy, to be used in place of the registry's. */
  val url: String =
    if (tls.isDefined) s"https://localhost:${server.getAddress.getPort}" else s"http://127.0.0.1:${server.getAddress.getPort}"

  /** Paths of the requests received so far, without their query strings. */
  def requests: List[String] = seen.asScala.toList

  /** The largest number of requests that were in flight at the same time. */
  def peak: Int = highest.get

  /** Whether the held requests were in flight together, as opposed to the gate giving up waiting for them. */
  def gateFilled: Boolean = gate.exists(_.filled)

  override def close(): Unit = {
    server.stop(0)
    workers.shutdownNow()
    ()
  }

  private def answer(exchange: HttpExchange): Unit = {
    val path = exchange.getRequestURI.getPath
    val body = exchange.getRequestBody.readAllBytes()
    seen.add(path)
    gate.foreach(_.pass(path))
    faults.find(_.hits(path)) match {
      case Some(fault) => fault.status.foreach(status => reply(exchange, status, RegistryProxy.errorBody(status)))
      case None        => relay(exchange, body)
    }
  }

  private def relay(exchange: HttpExchange, body: Array[Byte]): Unit = {
    val request  = HttpRequest
      .newBuilder(URI.create(target + exchange.getRequestURI.toString))
      .method(exchange.getRequestMethod, HttpRequest.BodyPublishers.ofByteArray(body))
    for {
      name  <- RegistryProxy.ForwardedHeaders
      value <- Option(exchange.getRequestHeaders.getFirst(name))
    } request.header(name, value)
    val response = forward.send(request.build(), HttpResponse.BodyHandlers.ofByteArray())
    reply(exchange, response.statusCode(), response.body())
  }

  private def reply(exchange: HttpExchange, status: Int, body: Array[Byte]): Unit = {
    exchange.getResponseHeaders.add("Content-Type", "application/vnd.schemaregistry.v1+json")
    exchange.sendResponseHeaders(status, body.length.toLong)
    exchange.getResponseBody.write(body)
  }
}

object RegistryProxy {

  private val Workers          = 64
  private val ForwardedHeaders = List("Authorization", "Accept", "Content-Type")

  /** Replaces the answer to the matching requests whose number, counted from 0, is in `turns`. Without a `status` the
    * connection is closed with no answer.
    */
  final class Fault private[RegistryProxy] (val status: Option[Int], matches: String => Boolean, turns: Int => Boolean) {
    private val count = new AtomicInteger(0)

    private[RegistryProxy] def hits(path: String): Boolean = matches(path) && turns(count.getAndIncrement())
  }

  object Fault {

    /** The first matching request is answered with `status`. */
    def once(status: Int)(matches: String => Boolean): Fault = new Fault(Some(status), matches, _ == 0)

    /** Every matching request is answered with `status`. */
    def always(status: Int)(matches: String => Boolean): Fault = new Fault(Some(status), matches, _ => true)

    /** One dropped connection as the plugin sees it: Java's HTTP client sends a dropped GET again by itself, so the proxy drops
      * two in a row.
      */
    def dropped(matches: String => Boolean): Fault = new Fault(None, matches, _ < 2)
  }

  /** Holds the matching requests until `size` of them have arrived, then a little longer, so that a request above the limit
    * would be seen. It opens for good once filled, or when `size` requests do not arrive in time.
    */
  final class Gate private[RegistryProxy] (size: Int, matches: String => Boolean) {
    private val arrivals = new CountDownLatch(size)
    private val gaveUp   = new AtomicBoolean(false)

    def filled: Boolean = arrivals.getCount == 0 && !gaveUp.get

    private[RegistryProxy] def pass(path: String): Unit =
      if (matches(path) && arrivals.getCount > 0) {
        arrivals.countDown()
        if (arrivals.await(Gate.ArrivalSeconds, TimeUnit.SECONDS)) Thread.sleep(Gate.SettleMillis)
        else {
          gaveUp.set(true)
          (0 until size).foreach(_ => arrivals.countDown())
        }
      }
  }

  object Gate {
    private val ArrivalSeconds = 3L
    private val SettleMillis   = 200L
  }

  /** How the proxy is reached over TLS: its certificate and whether a client has to show one too. */
  final class Tls private[RegistryProxy] (context: SSLContext, clientCertificate: Boolean) {

    private[RegistryProxy] def server(address: InetSocketAddress): HttpServer = {
      val https = HttpsServer.create(address, 0)
      https.setHttpsConfigurator(new HttpsConfigurator(context) {
        override def configure(parameters: HttpsParameters): Unit = {
          val accepted = context.getDefaultSSLParameters
          accepted.setNeedClientAuth(clientCertificate)
          parameters.setSSLParameters(accepted)
        }
      })
      https
    }
  }

  def apply(target: String, faults: Fault*): RegistryProxy = new RegistryProxy(target, faults.toList, None, None)

  /** A proxy at `https://localhost` that shows the certificate of `context`. */
  def https(target: String, context: SSLContext, clientCertificate: Boolean = false): RegistryProxy =
    new RegistryProxy(target, Nil, None, Some(new Tls(context, clientCertificate)))

  def gated(target: String, size: Int)(matches: String => Boolean): RegistryProxy =
    new RegistryProxy(target, Nil, Some(new Gate(size, matches)), None)

  private def loopback: InetSocketAddress = new InetSocketAddress("127.0.0.1", 0)

  /** The address of the TLS proxy, which is reached as `localhost`. That name may stand for more than one address, and a client
    * that refuses a certificate at one tries the next and reports what happened there, so the proxy listens on all of them.
    */
  private def everyAddress: InetSocketAddress = new InetSocketAddress(0)

  private def errorBody(status: Int): Array[Byte] =
    s"""{"error_code":$status,"message":"injected $status"}""".getBytes(StandardCharsets.UTF_8)
}

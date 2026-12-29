import com.sun.net.httpserver.{HttpExchange, HttpServer}

import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.net.{InetSocketAddress, URI}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import java.util.concurrent.{ConcurrentLinkedQueue, Executors}
import scala.jdk.CollectionConverters.*
import scala.util.matching.Regex

/** An HTTP proxy in front of a real Schema Registry: it forwards every request and records its path. */
final class RegistryProxy(target: String) {

  private val seen    = new ConcurrentLinkedQueue[String]
  private val fault   = new AtomicReference(Option.empty[RegistryProxy.Fault])
  private val forward = HttpClient.newHttpClient()
  private val workers = Executors.newCachedThreadPool { (work: Runnable) =>
    val thread = new Thread(work)
    thread.setDaemon(true)
    thread
  }
  private val server  = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)

  server.setExecutor(workers)
  server.createContext(
    "/",
    (exchange: HttpExchange) =>
      try answer(exchange)
      finally exchange.close(),
  )
  server.start()

  /** The address to use in place of the registry's. */
  val url: String = s"http://127.0.0.1:${server.getAddress.getPort}"

  /** The paths of the requests received since the last `reset`, without their query strings. */
  def requests: Seq[String] = seen.asScala.toSeq

  def reset(): Unit = seen.clear()

  /** Answers the next `times` requests whose path matches with `status`. */
  def fail(path: String, status: Int, times: Int = Int.MaxValue): Unit =
    fault.set(Some(RegistryProxy.Fault(path.r, status, new AtomicInteger(times))))

  /** Answers every request with `503` until `restore`, as a registry that is down. */
  def cut(): Unit = fail(".*", 503)

  def restore(): Unit = fault.set(None)

  private def answer(exchange: HttpExchange): Unit = {
    val path = exchange.getRequestURI.getPath
    seen.add(path)
    fault.get.filter(broken => broken.path.matches(path) && broken.left.getAndDecrement() > 0) match {
      case Some(broken) =>
        reply(exchange, broken.status, s"""{"error_code":${broken.status},"message":"injected"}""".getBytes(UTF_8))
      case None         => relay(exchange)
    }
  }

  private def reply(exchange: HttpExchange, status: Int, body: Array[Byte]): Unit = {
    exchange.getResponseHeaders.add("Content-Type", "application/vnd.schemaregistry.v1+json")
    exchange.sendResponseHeaders(status, body.length.toLong)
    exchange.getResponseBody.write(body)
  }

  private def relay(exchange: HttpExchange): Unit = {
    val request  = HttpRequest
      .newBuilder(URI.create(target + exchange.getRequestURI.toString))
      .method(exchange.getRequestMethod, HttpRequest.BodyPublishers.ofByteArray(exchange.getRequestBody.readAllBytes()))
    for {
      name  <- Seq("Authorization", "Accept", "Content-Type")
      value <- Option(exchange.getRequestHeaders.getFirst(name))
    } request.header(name, value)
    val response = forward.send(request.build(), HttpResponse.BodyHandlers.ofByteArray())
    reply(exchange, response.statusCode(), response.body())
  }
}

object RegistryProxy {
  private final case class Fault(path: Regex, status: Int, left: AtomicInteger)
}

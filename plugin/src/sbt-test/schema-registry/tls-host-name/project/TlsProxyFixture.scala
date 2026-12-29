import com.sun.net.httpserver.{HttpExchange, HttpHandler, HttpsConfigurator, HttpsServer}

import java.net.{HttpURLConnection, InetSocketAddress, URI}
import java.nio.file.{Files, Path, Paths}
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.{KeyManagerFactory, SSLContext}

/** Two HTTPS proxies in front of the registry of `RegistryFixture`: the certificate of one names `localhost`, the certificate
  * of the other names another host. The build trusts both, through the trust store named by `trust`.
  */
object TlsProxyFixture {

  private val password    = "changeit"
  private val directory   = removedOnExit(Files.createTempDirectory("tls-host-name"))
  private val foreignSeen = new AtomicInteger(0)

  private lazy val ownKeys     = certificateFor("localhost")
  private lazy val foreignKeys = certificateFor("other.example")

  private lazy val trustStore: Path = {
    val file  = removedOnExit(directory.resolve("trust.p12"))
    val store = KeyStore.getInstance("PKCS12")
    store.load(null, password.toCharArray)
    List(ownKeys, foreignKeys).foreach { keys =>
      val alias = keys.aliases.nextElement()
      store.setCertificateEntry(alias, keys.getCertificate(alias))
    }
    val out   = Files.newOutputStream(file)
    try store.store(out, password.toCharArray)
    finally out.close()
    file
  }

  lazy val ownUrl: String     = proxy(ownKeys, new AtomicInteger(0))
  lazy val foreignUrl: String = proxy(foreignKeys, foreignSeen)

  def trust: Map[String, String] = Map(
    "schema.registry.ssl.truststore.location" -> trustStore.toString,
    "schema.registry.ssl.truststore.password" -> password,
  )

  def requestsToForeign: Int = foreignSeen.get

  private def removedOnExit(path: Path): Path = {
    path.toFile.deleteOnExit()
    path
  }

  private def certificateFor(host: String): KeyStore = {
    val file    = directory.resolve(s"$host.p12")
    val keytool = Paths.get(System.getProperty("java.home"), "bin", "keytool").toString
    val command = List(keytool, "-genkeypair", "-alias", host, "-keyalg", "EC", "-dname", s"CN=$host", "-ext", s"san=dns:$host") ++
      List("-validity", "2", "-storetype", "PKCS12", "-keystore", file.toString, "-storepass", password)
    val exit    = scala.sys.process.Process(command).!
    require(exit == 0, s"keytool failed for $host")
    val store   = KeyStore.getInstance("PKCS12")
    val in      = Files.newInputStream(file)
    try store.load(in, password.toCharArray)
    finally in.close()
    Files.delete(file)
    store
  }

  private def proxy(keys: KeyStore, seen: AtomicInteger): String = {
    val target   = RegistryFixture.url
    val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm)
    managers.init(keys, password.toCharArray)
    val context  = SSLContext.getInstance("TLS")
    context.init(managers.getKeyManagers, null, null)
    val server   = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
    server.setHttpsConfigurator(new HttpsConfigurator(context))
    server.createContext(
      "/",
      new HttpHandler {
        override def handle(exchange: HttpExchange): Unit = {
          seen.incrementAndGet()
          try relay(target, exchange)
          finally exchange.close()
        }
      },
    )
    server.start()
    s"https://localhost:${server.getAddress.getPort}"
  }

  private def relay(target: String, exchange: HttpExchange): Unit = {
    val connection = URI.create(target + exchange.getRequestURI.toString).toURL.openConnection().asInstanceOf[HttpURLConnection]
    connection.setRequestMethod(exchange.getRequestMethod)
    List("Accept", "Content-Type").foreach { name =>
      Option(exchange.getRequestHeaders.getFirst(name)).foreach(connection.setRequestProperty(name, _))
    }
    val body       = exchange.getRequestBody.readAllBytes()
    if (body.nonEmpty) {
      connection.setDoOutput(true)
      connection.getOutputStream.write(body)
    }
    val status     = connection.getResponseCode
    val stream     = if (status < 400) connection.getInputStream else connection.getErrorStream
    val answer     = stream.readAllBytes()
    exchange.getResponseHeaders.add("Content-Type", "application/vnd.schemaregistry.v1+json")
    exchange.sendResponseHeaders(status, answer.length.toLong)
    exchange.getResponseBody.write(answer)
  }
}

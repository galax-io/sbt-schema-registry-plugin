import java.nio.file.{Files, Path}
import java.security.KeyStore
import javax.net.ssl.{HttpsURLConnection, KeyManager, KeyManagerFactory, SSLContext, TrustManager, TrustManagerFactory}
import scala.sys.process.Process
import scala.util.Using

/** Proxies over TLS with certificates made for the scenario: one names `localhost`, the other another host, and the
  * client of a proxy that asks for a certificate has one of its own.
  */
object Tls {

  private val password  = "changeit"
  private val directory = Files.createTempDirectory("scenario-tls")

  private lazy val ownKeys     = certificateFor("localhost")
  private lazy val foreignKeys = certificateFor("other.example")
  private lazy val clientKeys  = certificateFor("client")

  /** A trust store file that holds both certificates. */
  lazy val trustStore: Path = {
    val file  = directory.resolve("trust.p12")
    val store = certificatesOf(Seq(ownKeys, foreignKeys))
    Using.resource(Files.newOutputStream(file))(store.store(_, password.toCharArray))
    file
  }

  lazy val own: RegistryProxy     = new RegistryProxy(Scenario.registry, Some(serverContext(ownKeys)))
  lazy val foreign: RegistryProxy = new RegistryProxy(Scenario.registry, Some(serverContext(foreignKeys)))

  lazy val strict: RegistryProxy =
    new RegistryProxy(Scenario.registry, Some(serverContext(ownKeys, Some(clientKeys))), asksForCertificate = true)

  /** The settings that make the client of the plugin show its certificate. */
  def identity: Map[String, String] = Map(
    "schema.registry.ssl.keystore.location" -> clientStore.toString,
    "schema.registry.ssl.keystore.password" -> password,
    "schema.registry.ssl.keystore.type"     -> "PKCS12",
  )

  private lazy val clientStore: Path = {
    val _ = clientKeys
    directory.resolve("client.p12")
  }

  /** The settings that make the client of the plugin trust both certificates. */
  def trust: Map[String, String] = Map(
    "schema.registry.ssl.truststore.location" -> trustStore.toString,
    "schema.registry.ssl.truststore.password" -> password,
  )

  /** Makes the connections of the whole JVM trust both certificates, as `-Djavax.net.ssl.trustStore` would. */
  def trustByJvm(): Unit = connectByJvm(None)

  /** Like `trustByJvm`, and they show the client certificate too, as `-Djavax.net.ssl.keyStore` would. */
  def identifyByJvm(): Unit = connectByJvm(Some(clientKeys))

  private def connectByJvm(client: Option[KeyStore]): Unit = {
    val store   = KeyStore.getInstance("PKCS12")
    Using.resource(Files.newInputStream(trustStore))(store.load(_, password.toCharArray))
    val context = SSLContext.getInstance("TLS")
    context.init(client.map(keyManagers).orNull, trustManagers(store), null)
    HttpsURLConnection.setDefaultSSLSocketFactory(context.getSocketFactory)
  }

  private def keyManagers(keys: KeyStore): Array[KeyManager] = {
    val factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm)
    factory.init(keys, password.toCharArray)
    factory.getKeyManagers
  }

  private def trustManagers(store: KeyStore): Array[TrustManager] = {
    val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm)
    factory.init(store)
    factory.getTrustManagers
  }

  private def certificatesOf(all: Seq[KeyStore]): KeyStore = {
    val store = KeyStore.getInstance("PKCS12")
    store.load(null, password.toCharArray)
    all.foreach { keys =>
      val alias = keys.aliases.nextElement()
      store.setCertificateEntry(alias, keys.getCertificate(alias))
    }
    store
  }

  private def serverContext(keys: KeyStore, client: Option[KeyStore] = None): SSLContext = {
    val context = SSLContext.getInstance("TLS")
    context.init(keyManagers(keys), client.map(known => trustManagers(certificatesOf(Seq(known)))).orNull, null)
    context
  }

  private def certificateFor(host: String): KeyStore = {
    val file    = directory.resolve(s"$host.p12")
    val keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString
    val command = Seq(keytool, "-genkeypair", "-alias", host, "-keyalg", "EC", "-dname", s"CN=$host", "-ext", s"san=dns:$host") ++
      Seq("-validity", "2", "-storetype", "PKCS12", "-keystore", file.toString, "-storepass", password)
    require(Process(command).! == 0, s"keytool failed for $host")
    val store   = KeyStore.getInstance("PKCS12")
    Using.resource(Files.newInputStream(file))(store.load(_, password.toCharArray))
    store
  }
}

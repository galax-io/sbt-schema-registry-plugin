import java.nio.file.{Files, Path}
import java.security.KeyStore
import javax.net.ssl.{HttpsURLConnection, KeyManagerFactory, SSLContext, TrustManagerFactory}
import scala.sys.process.Process
import scala.util.Using

/** Proxies over TLS with certificates made for the scenario: one names `localhost`, the other another host. */
object Tls {

  private val password  = "changeit"
  private val directory = Files.createTempDirectory("scenario-tls")

  private lazy val ownKeys     = certificateFor("localhost")
  private lazy val foreignKeys = certificateFor("other.example")

  /** A trust store file that holds both certificates. */
  lazy val trustStore: Path = {
    val file  = directory.resolve("trust.p12")
    val store = KeyStore.getInstance("PKCS12")
    store.load(null, password.toCharArray)
    Seq(ownKeys, foreignKeys).foreach { keys =>
      val alias = keys.aliases.nextElement()
      store.setCertificateEntry(alias, keys.getCertificate(alias))
    }
    Using.resource(Files.newOutputStream(file))(store.store(_, password.toCharArray))
    file
  }

  lazy val own: RegistryProxy     = new RegistryProxy(Scenario.registry, Some(serverContext(ownKeys)))
  lazy val foreign: RegistryProxy = new RegistryProxy(Scenario.registry, Some(serverContext(foreignKeys)))

  /** The settings that make the client of the plugin trust both certificates. */
  def trust: Map[String, String] = Map(
    "schema.registry.ssl.truststore.location" -> trustStore.toString,
    "schema.registry.ssl.truststore.password" -> password,
  )

  /** Makes the connections of the whole JVM trust both certificates, as `-Djavax.net.ssl.trustStore` would. */
  def trustByJvm(): Unit = {
    val store    = KeyStore.getInstance("PKCS12")
    Using.resource(Files.newInputStream(trustStore))(store.load(_, password.toCharArray))
    val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm)
    managers.init(store)
    val context  = SSLContext.getInstance("TLS")
    context.init(null, managers.getTrustManagers, null)
    HttpsURLConnection.setDefaultSSLSocketFactory(context.getSocketFactory)
  }

  private def serverContext(keys: KeyStore): SSLContext = {
    val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm)
    managers.init(keys, password.toCharArray)
    val context  = SSLContext.getInstance("TLS")
    context.init(managers.getKeyManagers, null, null)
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

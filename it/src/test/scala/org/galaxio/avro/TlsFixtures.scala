package org.galaxio.avro

import org.scalatest.Assertions

import java.nio.file.{Files, Path}
import java.security.KeyStore
import javax.net.ssl.{HttpsURLConnection, KeyManagerFactory, SSLContext, TrustManagerFactory}
import scala.sys.process._
import scala.util.Using

/** Certificates made for a test, the TLS contexts that use them and a JVM set up with them. */
trait TlsFixtures extends Assertions {

  protected val storePassword = "changeit"

  protected def withTempDir[A](test: Path => A): A = {
    val dir = Files.createTempDirectory("tls-it")
    try test(dir)
    finally Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(Files.deleteIfExists(_))
  }

  protected def load(file: Path): KeyStore = {
    val store = KeyStore.getInstance("PKCS12")
    Using.resource(Files.newInputStream(file))(store.load(_, storePassword.toCharArray))
    store
  }

  /** A key store with a new self-signed certificate for the given host. */
  protected def certificateFor(host: String, dir: Path): KeyStore = {
    val file    = dir.resolve(s"$host.p12")
    val keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString
    val command =
      Seq(keytool, "-genkeypair", "-alias", host, "-keyalg", "EC", "-dname", s"CN=$host", "-ext", s"san=dns:$host") ++
        Seq("-validity", "2", "-storetype", "PKCS12", "-keystore", file.toString, "-storepass", storePassword)
    assert(command.!(ProcessLogger(_ => ())) == 0)
    load(file)
  }

  /** A trust store file with the certificates of the given key stores. */
  protected def trustOf(dir: Path, stores: KeyStore*): Path = {
    val file  = dir.resolve("trust.p12")
    val trust = KeyStore.getInstance("PKCS12")
    trust.load(null, storePassword.toCharArray)
    stores.foreach { store =>
      val alias = store.aliases.nextElement()
      trust.setCertificateEntry(alias, store.getCertificate(alias))
    }
    Using.resource(Files.newOutputStream(file))(trust.store(_, storePassword.toCharArray))
    file
  }

  protected def contextOf(keys: KeyStore, trust: Path): SSLContext = {
    val keyManagers   = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm)
    val trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm)
    keyManagers.init(keys, storePassword.toCharArray)
    trustManagers.init(load(trust))
    val context       = SSLContext.getInstance("TLS")
    context.init(keyManagers.getKeyManagers, trustManagers.getTrustManagers, null)
    context
  }

  /** Runs `test` in a JVM set up with a trust store and a client certificate. The JVM reads `javax.net.ssl.*` for its default
    * connections only once, so their socket factory is replaced as well. Suites run side by side in one JVM, so they take
    * turns.
    */
  protected def withJvmTls[A](context: SSLContext, trust: Path)(test: => A): A = TlsFixtures.jvmSettings.synchronized {
    val settings = Map("javax.net.ssl.trustStore" -> trust.toString, "javax.net.ssl.trustStorePassword" -> storePassword)
    val before   = settings.keys.map(name => name -> Option(System.getProperty(name))).toList
    val factory  = HttpsURLConnection.getDefaultSSLSocketFactory
    settings.foreach { case (name, value) => System.setProperty(name, value) }
    HttpsURLConnection.setDefaultSSLSocketFactory(context.getSocketFactory)
    try test
    finally {
      HttpsURLConnection.setDefaultSSLSocketFactory(factory)
      before.foreach { case (name, value) => value.fold(System.clearProperty(name))(System.setProperty(name, _)) }
    }
  }
}

object TlsFixtures {

  /** Held while the TLS settings of the whole JVM are replaced. */
  private val jvmSettings = new Object
}

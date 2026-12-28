package org.galaxio.avro

import io.confluent.kafka.schemaregistry.avro.AvroSchema
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import sbt.util.Logger

import java.nio.file.{Files, Path}
import java.security.KeyStore
import javax.net.ssl.{HttpsURLConnection, KeyManagerFactory, SSLContext, SSLHandshakeException, TrustManagerFactory}
import scala.sys.process._
import scala.util.Using

/** The download over TLS in a build without auth and client properties, where the JVM's own settings must apply. The registry is
  * real and stands behind a proxy with a certificate made for the test; the JVM trusts that certificate, whatever host it names.
  */
class TlsIntegrationSpec extends AnyFlatSpec with Matchers with SchemaRegistryContainerSuite {

  private val subject    = "it-tls"
  private val schemaJson = """{"type":"record","name":"ItTls","namespace":"org.galaxio","fields":[{"name":"id","type":"long"}]}"""
  private val password   = "changeit"

  override protected def registerSubjects(): Unit = {
    registryClient.register(subject, new AvroSchema(schemaJson))
    ()
  }

  private def withTempDir[A](test: Path => A): A = {
    val dir = Files.createTempDirectory("tls-it")
    try test(dir)
    finally Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(Files.deleteIfExists(_))
  }

  private def load(file: Path): KeyStore = {
    val store = KeyStore.getInstance("PKCS12")
    Using.resource(Files.newInputStream(file))(store.load(_, password.toCharArray))
    store
  }

  /** A key store with a new self-signed certificate for the given host. */
  private def certificateFor(host: String, dir: Path): KeyStore = {
    val file    = dir.resolve(s"$host.p12")
    val keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString
    val command = Seq(keytool, "-genkeypair", "-alias", host, "-keyalg", "EC", "-dname", s"CN=$host", "-ext", s"san=dns:$host") ++
      Seq("-validity", "2", "-storetype", "PKCS12", "-keystore", file.toString, "-storepass", password)
    command.!(ProcessLogger(_ => ())) shouldBe 0
    load(file)
  }

  /** A trust store file with the certificates of the given key stores. */
  private def trustOf(dir: Path, stores: KeyStore*): Path = {
    val file  = dir.resolve("trust.p12")
    val trust = KeyStore.getInstance("PKCS12")
    trust.load(null, password.toCharArray)
    stores.foreach { store =>
      val alias = store.aliases.nextElement()
      trust.setCertificateEntry(alias, store.getCertificate(alias))
    }
    Using.resource(Files.newOutputStream(file))(trust.store(_, password.toCharArray))
    file
  }

  private def contextOf(keys: KeyStore, trust: Path): SSLContext = {
    val keyManagers   = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm)
    val trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm)
    keyManagers.init(keys, password.toCharArray)
    trustManagers.init(load(trust))
    val context       = SSLContext.getInstance("TLS")
    context.init(keyManagers.getKeyManagers, trustManagers.getTrustManagers, null)
    context
  }

  /** Runs `test` in a JVM set up with a trust store and a client certificate. The JVM reads `javax.net.ssl.*` for its default
    * connections only once, so their socket factory is replaced as well.
    */
  private def withJvmTls[A](context: SSLContext, trust: Path)(test: => A): A = {
    val settings = Map("javax.net.ssl.trustStore" -> trust.toString, "javax.net.ssl.trustStorePassword" -> password)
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

  private def download(url: String, dir: Path): Either[DownloadError, DownloadSummary] = {
    val cfg = DownloadConfig(
      subjects = Seq(RegistrySubject(subject, 1)),
      patterns = Nil,
      incremental = true,
      parallelism = 4,
      retries = 0,
      resolveReferences = true,
      targetFolder = dir.resolve("avro"),
      manifestFile = dir.resolve(".schema-versions.json"),
    )
    DownloadOrchestrator.runForBuild(url, Downloader.defaultCacheSize, None, Map.empty, cfg, Logger.Null)
  }

  /** Downloads through a proxy whose certificate names `host` and returns the result with the paths the proxy was asked for. */
  private def downloadFrom(
      host: String,
      clientCertificate: Boolean = false,
  ): (Either[DownloadError, DownloadSummary], List[String]) =
    withTempDir { dir =>
      val server = certificateFor(host, dir)
      val client = certificateFor("client", dir)
      val trust  = trustOf(dir, server, client)
      Using.resource(RegistryProxy.https(registryUrl, contextOf(server, trust), clientCertificate)) { proxy =>
        val result = withJvmTls(contextOf(client, trust), trust)(download(proxy.url, dir))
        (result, proxy.requests)
      }
    }

  private def causes(error: DownloadError): List[Throwable] =
    Iterator.iterate(error.cause.orNull)(_.getCause).takeWhile(_ != null).toList

  "schemaRegistryDownload" should "read from a registry whose certificate names its host" in {
    downloadFrom("localhost")._1 shouldBe Right(DownloadSummary(1, 0, Nil))
  }

  it should "refuse a registry whose certificate names another host" in {
    val (result, requests) = downloadFrom("other.example")

    result.left.map(causes(_).exists(_.isInstanceOf[SSLHandshakeException])) shouldBe Left(true)
    requests shouldBe Nil
  }

  it should "show the client certificate of the JVM to a registry that asks for one" in {
    downloadFrom("localhost", clientCertificate = true)._1 shouldBe Right(DownloadSummary(1, 0, Nil))
  }
}

package org.galaxio.avro

import io.confluent.kafka.schemaregistry.avro.AvroSchema
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import sbt.util.Logger

import java.nio.file.Path
import javax.net.ssl.SSLHandshakeException
import scala.util.Using

/** The download over TLS in a build without auth and client properties, where the JVM's own settings must apply. The registry
  * is real and stands behind a proxy with a certificate made for the test; the JVM trusts that certificate, whatever host it
  * names.
  */
class TlsIntegrationSpec extends AnyFlatSpec with Matchers with SchemaRegistryContainerSuite with TlsFixtures {

  private val subject    = "it-tls"
  private val schemaJson =
    """{"type":"record","name":"ItTls","namespace":"org.galaxio","fields":[{"name":"id","type":"long"}]}"""

  override protected def registerSubjects(): Unit = {
    registryClient.register(subject, new AvroSchema(schemaJson))
    ()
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

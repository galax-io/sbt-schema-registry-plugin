package org.galaxio.avro

import io.confluent.kafka.schemaregistry.avro.AvroSchema
import io.confluent.kafka.schemaregistry.client.SchemaRegistryClient
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import sbt.util.Logger

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import javax.net.ssl.{SSLHandshakeException, SSLPeerUnverifiedException}
import scala.util.Using

/** The four tasks over TLS in a build with auth or client properties. The registry is real and stands behind a proxy whose
  * certificate the JVM trusts and which names either the host of the address or another one.
  */
class TlsHostNameIntegrationSpec extends AnyFlatSpec with Matchers with SchemaRegistryContainerSuite with TlsFixtures {

  private val subject    = "it-tls-host-name"
  private val schemaJson =
    """{"type":"record","name":"ItTlsHostName","namespace":"org.galaxio","fields":[{"name":"id","type":"long"}]}"""
  private val algorithm  = "schema.registry.ssl.endpoint.identification.algorithm"
  private val auth       = Some(SchemaRegistryAuth.BasicAuth("sr-user", "sr-password"))
  private val unrelated  = Map("retries.wait.ms" -> "1")
  private val tasks      = List("download", "register", "testCompatibility", "listSubjects")

  private val clientSettings = List[(String, Option[SchemaRegistryAuth], Map[String, String])](
    ("a password", auth, Map.empty),
    ("a client property alone", None, unrelated),
    ("the Apache HTTP client", auth, Map("use.apache.http.client" -> "true")),
  )

  /** Success, or the exception a task failed with. */
  private type Outcome = Either[Option[Throwable], Unit]

  override protected def registerSubjects(): Unit = {
    registryClient.register(subject, new AvroSchema(schemaJson))
    ()
  }

  /** What the four tasks end with, each with a client made as the plugin makes it. */
  private def runTasks(
      url: String,
      auth: Option[SchemaRegistryAuth],
      properties: Map[String, String],
      dir: Path,
  ): Map[String, Outcome] = {
    def withClient[A](use: SchemaRegistryClient => A): A =
      Using.resource(Downloader.buildClient(url, Downloader.defaultCacheSize, auth, properties))(use)

    val schema       = Files.write(dir.resolve("Schema.avsc"), schemaJson.getBytes(StandardCharsets.UTF_8))
    val registration = RegistryRegistration(subject, schema.toFile)
    val cfg          = DownloadConfig(
      subjects = Seq(RegistrySubject(subject, 1)),
      patterns = Nil,
      incremental = false,
      parallelism = 4,
      retries = 0,
      resolveReferences = true,
      targetFolder = dir.resolve("avro"),
      manifestFile = dir.resolve(".schema-versions.json"),
    )

    val download: Outcome      =
      DownloadOrchestrator.runForBuild(url, Downloader.defaultCacheSize, auth, properties, cfg, Logger.Null) match {
        case Right(summary) if summary.failed.isEmpty => Right(())
        case Right(summary)                           => Left(summary.failed.flatMap(_._2.cause).headOption)
        case Left(error)                              => Left(error.cause)
      }
    val register: Outcome      =
      withClient(Registrar.registerAll(_, List(registration))).collectFirst { case Left(error) => error }
        .fold[Outcome](Right(()))(error => Left(error.cause))
    val compatibility: Outcome = withClient(CompatibilityChecker.checkAll(_, List(registration))).results match {
      case List(CompatibilityResult.Compatible(_))    => Right(())
      case List(CompatibilityResult.Failed(_, error)) => Left(error.cause)
      case _                                          => Left(None)
    }
    val list: Outcome          = withClient(SubjectExplorer.listAll(_, None)) match {
      case Right(_)    => Right(())
      case Left(error) => Left(error.cause)
    }

    Map("download" -> download, "register" -> register, "testCompatibility" -> compatibility, "listSubjects" -> list)
  }

  /** Runs the tasks against a proxy whose certificate names `host`; returns what they ended with and the paths the proxy was
    * asked for.
    */
  private def through(
      host: String,
      auth: Option[SchemaRegistryAuth],
      properties: Map[String, String],
  ): (Map[String, Outcome], List[String]) =
    withTempDir { dir =>
      val server  = certificateFor(host, dir)
      val trust   = trustOf(dir, server)
      val context = contextOf(server, trust)
      Using.resource(RegistryProxy.https(registryUrl, context)) { proxy =>
        val outcomes = withJvmTls(context, trust)(runTasks(proxy.url, auth, properties, dir))
        (outcomes, proxy.requests)
      }
    }

  private def refusedHandshake(outcome: Outcome): Boolean =
    outcome.left.exists(_.exists { thrown =>
      Iterator.iterate(thrown)(_.getCause).takeWhile(_ != null).exists {
        case _: SSLHandshakeException | _: SSLPeerUnverifiedException => true
        case _                                                        => false
      }
    })

  private def refused(outcomes: Map[String, Outcome]): Map[String, Boolean] =
    outcomes.map { case (task, outcome) => task -> refusedHandshake(outcome) }

  private val everyTaskRefused: Map[String, Boolean] = tasks.map(_ -> true).toMap
  private val everyTaskPassed: Map[String, Outcome]  = tasks.map(_ -> (Right(()): Outcome)).toMap

  for ((name, password, properties) <- clientSettings) {
    "Each task" should s"refuse a certificate for another host and send it nothing, with $name" in {
      val (outcomes, requests) = through("other.example", password, properties)

      withClue(outcomes)(refused(outcomes) shouldBe everyTaskRefused)
      requests shouldBe Nil
    }

    it should s"pass with a certificate for the host of the address, with $name" in {
      through("localhost", password, properties)._1 shouldBe everyTaskPassed
    }
  }

  for (value <- List("none", ""))
    it should s"accept a certificate for another host when the build sets the algorithm to '$value'" in {
      through("other.example", auth, Map(algorithm -> value))._1 shouldBe everyTaskPassed
    }

  it should "refuse a certificate for another host when the build sets the algorithm to https" in {
    val (outcomes, requests) = through("other.example", auth, Map(algorithm -> "https"))

    refused(outcomes) shouldBe everyTaskRefused
    requests shouldBe Nil
  }

  "A list of addresses" should "pass over the one whose certificate names another host and send it nothing" in {
    withTempDir { dir =>
      val foreign = certificateFor("other.example", dir)
      val own     = certificateFor("localhost", dir)
      val trust   = trustOf(dir, foreign, own)
      Using.resources(
        RegistryProxy.https(registryUrl, contextOf(foreign, trust)),
        RegistryProxy.https(registryUrl, contextOf(own, trust)),
      ) { (first, second) =>
        val outcomes = withJvmTls(contextOf(own, trust), trust)(runTasks(s"${first.url},${second.url}", auth, Map.empty, dir))

        outcomes shouldBe everyTaskPassed
        first.requests shouldBe Nil
        second.requests should not be empty
      }
    }
  }
}

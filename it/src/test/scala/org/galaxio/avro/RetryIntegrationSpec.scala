package org.galaxio.avro

import io.confluent.kafka.schemaregistry.avro.AvroSchema
import io.confluent.kafka.schemaregistry.client.rest.exceptions.RestClientException
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import sbt.util.Logger

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scala.util.Using

/** How often the download task asks a failing registry, seen by a proxy in front of a real one. Runs go through
  * `DownloadOrchestrator.runForBuild`, the method the sbt task calls.
  */
class RetryIntegrationSpec extends AnyFlatSpec with Matchers with SchemaRegistryContainerSuite {

  import RegistryProxy.Fault

  private val subject    = "it-retry-order"
  private val schemaJson =
    """{"type":"record","name":"ItRetryOrder","namespace":"org.galaxio","fields":[{"name":"id","type":"long"}]}"""

  private val pinned = RegistrySubject(subject, 1)
  private val latest = RegistrySubject.latest(subject)

  private val quickClientRetries = Map("retries.wait.ms" -> "1", "retries.max.wait.ms" -> "1")
  private val basicAuth          = Some(SchemaRegistryAuth.BasicAuth("user", "password"))

  /** The ways a build can configure the client: they decide whether Confluent's client retries by itself. */
  private val clientSettings: List[(String, Option[SchemaRegistryAuth], Map[String, String])] = List(
    ("no client settings", None, Map.empty),
    ("BasicAuth", basicAuth, Map.empty),
    ("a client property", None, quickClientRetries),
  )

  private val isList: String => Boolean   = _ == "/subjects"
  private val isSchema: String => Boolean = _.startsWith(s"/subjects/$subject/versions/")

  override protected def registerSubjects(): Unit = {
    registryClient.register(subject, new AvroSchema(schemaJson))
    ()
  }

  private def withTempDir[A](test: Path => A): A = {
    val dir = Files.createTempDirectory("retry-it")
    try test(dir)
    finally Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(Files.deleteIfExists(_))
  }

  private def config(
      dir: Path,
      subjects: Seq[RegistrySubject],
      patterns: Seq[String] = Nil,
      retries: Int = 3,
      resolveReferences: Boolean = true,
  ): DownloadConfig =
    DownloadConfig(
      subjects = subjects,
      patterns = patterns,
      incremental = true,
      parallelism = 4,
      retries = retries,
      resolveReferences = resolveReferences,
      targetFolder = dir.resolve("avro"),
      manifestFile = dir.resolve(".schema-versions.json"),
    )

  private def download(
      url: String,
      cfg: DownloadConfig,
      auth: Option[SchemaRegistryAuth] = None,
      properties: Map[String, String] = Map.empty,
  ): Either[DownloadError, DownloadSummary] =
    DownloadOrchestrator.runForBuild(url, Downloader.defaultCacheSize, auth, properties, cfg, Logger.Null)

  private def errorOf(result: Either[DownloadError, DownloadSummary]): Option[DownloadError] =
    result.fold(Some(_), _.failed.headOption.map(_._2))

  private def statusOf(error: DownloadError): Option[Int] =
    Iterator.iterate(error.cause.orNull)(_.getCause).takeWhile(_ != null).collectFirst { case e: RestClientException =>
      e.getStatus
    }

  /** Every kind of read of the task: the configuration that makes it and the requests that belong to it. */
  private val reads: List[(String, Path => DownloadConfig, String => Boolean)] = List(
    ("the subject list", config(_, Nil, patterns = Seq(s"$subject.*")), isList),
    ("the references of a schema", config(_, Seq(pinned)), isSchema),
    ("the latest version", config(_, Seq(latest), resolveReferences = false), isSchema),
    ("the body of a schema", config(_, Seq(pinned), resolveReferences = false), isSchema),
  )

  private val transient: List[(String, (String => Boolean) => Fault)] = List(
    ("a 429", Fault.once(429)),
    ("a 503", Fault.once(503)),
    ("a dropped connection", Fault.dropped),
  )

  for ((read, cfg, matches) <- reads; (failure, fault) <- transient)
    "schemaRegistryDownload" should s"survive $failure on $read" in withTempDir { dir =>
      Using.resource(RegistryProxy(registryUrl, fault(matches))) { proxy =>
        val result = download(proxy.url, cfg(dir))
        errorOf(result) shouldBe None
        Files.exists(dir.resolve("avro").resolve(s"$subject-1.avsc")) shouldBe true
      }
    }

  for (status <- List(400, 401, 403, 404, 409, 422))
    it should s"send one request and fail when the registry answers $status" in {
      for (target <- List(pinned, latest); resolve <- List(true, false)) withTempDir { dir =>
        Using.resource(RegistryProxy(registryUrl, Fault.always(status)(isSchema))) { proxy =>
          val result = download(proxy.url, config(dir, Seq(target), resolveReferences = resolve))
          withClue(s"$target, references $resolve: ") {
            errorOf(result).flatMap(statusOf) shouldBe Some(status)
            proxy.requests should have size 1
          }
        }
      }
    }

  for ((settings, auth, properties) <- clientSettings; resolve <- List(true, false)) {
    val mode = s"with $settings, references ${if (resolve) "on" else "off"}"

    it should s"send one request per attempt while the registry answers 503 $mode" in withTempDir { dir =>
      Using.resource(RegistryProxy(registryUrl, Fault.always(503)(isSchema))) { proxy =>
        val result = download(proxy.url, config(dir, Seq(pinned), resolveReferences = resolve), auth, properties)
        errorOf(result).flatMap(statusOf) shouldBe Some(503)
        proxy.requests should have size 4
      }
    }

    it should s"send a single request without retries $mode" in {
      for (status <- List(429, 503)) withTempDir { dir =>
        Using.resource(RegistryProxy(registryUrl, Fault.always(status)(isSchema))) { proxy =>
          download(proxy.url, config(dir, Seq(pinned), retries = 0, resolveReferences = resolve), auth, properties)
          withClue(s"$status: ")(proxy.requests should have size 1)
        }
      }
    }
  }

  it should "pass the user's own max.retries to the client" in withTempDir { dir =>
    Using.resource(RegistryProxy(registryUrl, Fault.always(503)(isSchema))) { proxy =>
      val properties = quickClientRetries + ("max.retries" -> "2")
      download(proxy.url, config(dir, Seq(pinned), retries = 0), properties = properties)
      proxy.requests should have size 3
    }
  }

  private def schemaFile(dir: Path): File =
    Files.write(dir.resolve("Order.avsc"), schemaJson.getBytes(StandardCharsets.UTF_8)).toFile

  private def registrationRequests(auth: Option[SchemaRegistryAuth], properties: Map[String, String]): Int =
    withTempDir { dir =>
      Using.resource(RegistryProxy(registryUrl, Fault.always(503)(_ => true))) { proxy =>
        Using.resource(Downloader.buildClient(proxy.url, auth = auth, properties = properties)) { client =>
          Registrar.registerAll(client, List(RegistryRegistration("it-retry-new", schemaFile(dir))))
          proxy.requests.size
        }
      }
    }

  "schemaRegistryRegister" should "keep the retries of the client it had: none without settings, three with them" in {
    registrationRequests(None, Map.empty) shouldBe 1
    registrationRequests(basicAuth, quickClientRetries) shouldBe 4
  }
}

package org.galaxio.avro

import io.confluent.kafka.schemaregistry.avro.AvroSchema
import io.confluent.kafka.schemaregistry.client.SchemaRegistryClient
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import sbt.util.Logger

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scala.util.Using

/** A list of registry addresses whose first one does not answer. The client of every task comes from `Downloader.buildClient`,
  * as in the sbt tasks.
  */
class MultiUrlIntegrationSpec extends AnyFlatSpec with Matchers with SchemaRegistryContainerSuite {

  private val subject     = "it-multi-url"
  private val schemaJson  =
    """{"type":"record","name":"ItMultiUrl","namespace":"org.galaxio","fields":[{"name":"id","type":"long"}]}"""
  private val unreachable = "http://127.0.0.1:1"

  private val clientSettings = List(
    "no client settings" -> Map.empty[String, String],
    "a client property"  -> Map("retries.wait.ms" -> "1"),
  )

  /** The ways to write the list, each with the address that does not answer first. */
  private val spellings: List[(String, String => String)] = List(
    ("two addresses", registry => s"$unreachable,$registry"),
    ("spaces around the comma", registry => s" $unreachable , $registry "),
    ("a comma at the start", registry => s",$unreachable,$registry"),
    ("a doubled comma", registry => s"$unreachable,,$registry"),
    ("a comma at the end", registry => s"$unreachable,$registry,"),
  )

  override protected def registerSubjects(): Unit = {
    registryClient.register(subject, new AvroSchema(schemaJson))
    ()
  }

  private def withTempDir(test: Path => Any): Unit = {
    val dir = Files.createTempDirectory("multi-url-it")
    try test(dir)
    finally Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(Files.deleteIfExists(_))
  }

  private def registration(dir: Path, name: String): RegistryRegistration =
    RegistryRegistration(name, Files.write(dir.resolve("Schema.avsc"), schemaJson.getBytes(StandardCharsets.UTF_8)).toFile)

  private def withClient[A](properties: Map[String, String])(use: SchemaRegistryClient => A): A =
    Using.resource(Downloader.buildClient(s"$unreachable,$registryUrl", properties = properties))(use)

  for ((settings, properties) <- clientSettings; (spelling, addresses) <- spellings)
    "schemaRegistryDownload" should s"use the second address, written with $spelling and $settings" in withTempDir { dir =>
      val cfg    = DownloadConfig(
        subjects = Seq(RegistrySubject(subject, 1)),
        patterns = Nil,
        incremental = true,
        parallelism = 4,
        retries = 0,
        resolveReferences = true,
        targetFolder = dir.resolve("avro"),
        manifestFile = dir.resolve(".schema-versions.json"),
      )
      val result = DownloadOrchestrator.runForBuild(
        addresses(registryUrl),
        Downloader.defaultCacheSize,
        None,
        properties,
        cfg,
        Logger.Null,
      )

      result shouldBe Right(DownloadSummary(1, 0, Nil))
    }

  for ((settings, properties) <- clientSettings) {
    "schemaRegistryRegister" should s"use the second address with $settings" in withTempDir { dir =>
      withClient(properties)(Registrar.registerAll(_, List(registration(dir, "it-multi-url-new")))).head.isRight shouldBe true
    }

    "schemaRegistryTestCompatibility" should s"use the second address with $settings" in withTempDir { dir =>
      withClient(properties)(CompatibilityChecker.checkOne(_, registration(dir, subject))) shouldBe
        CompatibilityResult.Compatible(subject)
    }

    "schemaRegistryListSubjects" should s"use the second address with $settings" in {
      withClient(properties)(SubjectExplorer.listAll(_, Some(subject))).map(_.subjects.map(_.name)).getOrElse(Nil) should
        contain(subject)
    }
  }
}

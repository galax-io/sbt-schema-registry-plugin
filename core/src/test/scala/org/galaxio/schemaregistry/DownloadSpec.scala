package org.galaxio.schemaregistry

import org.scalatest.EitherValues
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.net.ServerSocket
import java.nio.charset.StandardCharsets.UTF_8
import scala.concurrent.duration.*
import scala.util.Using

class DownloadSpec extends AnyFlatSpec with Matchers with EitherValues with TempFolder {

  private val nowhere = "http://127.0.0.1:1"

  private def config: DownloadConfig =
    DownloadConfig(
      urls = Seq(nowhere),
      subjects = Seq(RegistrySubject.latest("orders-value")),
      targetFolder = folder,
      cleanup = false,
      timeout = 5.seconds,
      auth = None,
      properties = Map.empty,
      parallelism = 4,
      retries = 0,
    )

  private def refused(invalid: DownloadConfig): String = Download.run(invalid).left.value.message

  "A setting outside its limits" should "be refused by name before the registry is asked" in {
    val cases = Seq(
      config.copy(parallelism = 0)                                                           -> "schemaRegistryParallelism",
      config.copy(parallelism = 33)                                                          -> "schemaRegistryParallelism",
      config.copy(retries = -1)                                                              -> "schemaRegistryRetries",
      config.copy(retries = 11)                                                              -> "schemaRegistryRetries",
      config.copy(timeout = Duration.Zero)                                                   -> "schemaRegistryTimeout",
      config.copy(timeout = Int.MaxValue.millis + 1.milli)                                   -> "schemaRegistryTimeout",
      config.copy(urls = Seq.empty)                                                          -> "schemaRegistryUrls",
      config.copy(urls = Seq("http://127.0.0.1:1\nx"))                                       -> "schemaRegistryUrls",
      config.copy(subjects = Seq(RegistrySubject.pinned("orders-value", 0)))                 -> "orders-value",
      config.copy(subjects = Seq(RegistrySubject.latest("")))                                -> "subject name",
      config.copy(subjects = Seq(RegistrySubject.matching("(")))                             -> "regular expression",
      config.copy(properties = Map("schema.registry.bearer.auth.logical.cluster" -> "a\tb")) -> "bearer.auth.logical.cluster",
    )

    cases.foreach { case (invalid, named) => refused(invalid) should include(named) }
  }

  it should "be accepted at its limits" in {
    Seq(
      config.copy(parallelism = 1, retries = 10, timeout = Int.MaxValue.millis, subjects = Seq.empty),
      config.copy(parallelism = 32, retries = 0, urls = Seq.empty, subjects = Seq.empty),
    ).foreach(valid => Download.run(valid).value.files shouldBe empty)
  }

  "The registry of a manifest" should "be the same for the same addresses in any order, with or without a slash" in {
    Download.identity(Seq("http://b:1/", "http://a:1"), Map.empty) shouldBe
      Download.identity(Seq("http://a:1/", "http://b:1"), Map.empty)
  }

  it should "be the same with a login in an address as without one" in {
    Download.identity(Seq("http://al:word@a:1"), Map.empty) shouldBe Download.identity(Seq("http://a:1"), Map.empty)
  }

  it should "differ for another address or another logical cluster" in {
    val cluster = "bearer.auth.logical.cluster"
    val all     = Seq(
      Download.identity(Seq("http://a:1"), Map.empty),
      Download.identity(Seq("http://b:1"), Map.empty),
      Download.identity(Seq("http://a:1"), Map(cluster -> "one")),
      Download.identity(Seq("http://a:1"), Map(s"schema.registry.$cluster" -> "two")),
    )

    all.distinct shouldBe all
  }

  "The text of a configuration" should "hold no password, secret property or login of an address" in {
    val text = config
      .copy(
        urls = Seq("http://alice:address-word@127.0.0.1:1", "bob:other-word@127.0.0.1:2"),
        auth = Some(SchemaRegistryAuth.BasicAuth("key", "auth-word")),
        properties = Map("ssl.keystore.password" -> "store-word", "proxy.host" -> "proxy-name"),
      )
      .toString

    Seq("address-word", "other-word", "auth-word", "store-word").foreach(secret => (text should not).include(secret))
    (text should not).include("alice")
    Seq("***", "127.0.0.1:2", "proxy-name", "orders-value").foreach(plain => text should include(plain))
  }

  it should "hold no password of an address, however the address is written" in {
    val addresses = Seq(
      " http://a:pass-word@127.0.0.1:1",
      "http://a:/pass-word@127.0.0.1:1",
      "http://a:12/pass-word@127.0.0.1:1",
      "a:pass-word@127.0.0.1:1 ",
    )

    (config.copy(urls = addresses).toString should not).include("pass-word")
  }

  "A download" should "refuse addresses with different logins" in {
    refused(config.copy(urls = Seq("http://a:one@127.0.0.1:1", "http://a:two@127.0.0.1:1"))) should include("different logins")
  }

  it should "show no secret when the client cannot be set up" in {
    val mistaken = Map("proxy.host" -> "proxy", "proxy.port" -> "key-word", "ssl.key.password" -> "key-word")

    val error = refused(config.copy(properties = mistaken))

    error should include("***")
    (error should not).include("key-word")
  }

  it should "end about when its deadline passes, however often the registry would be tried again" in {
    Using.resource(ServerSocket(0)) { silent =>
      val address = s"http://127.0.0.1:${silent.getLocalPort}"
      val started = System.nanoTime()

      refused(config.copy(urls = Seq(address), timeout = 3.seconds, retries = 10)) should include("orders-value")

      (System.nanoTime() - started).nanos should be < 5.seconds
    }
  }

  it should "need no registry for a pinned version it has of the same addresses, and ask again for other ones" in {
    val content = "body"
    write("orders-value-1.avsc", content)
    Manifest.write(
      folder,
      Seq(
        ManifestEntry(
          Download.identity(Seq(nowhere), Map.empty),
          "orders-value-1.avsc",
          "orders-value",
          1,
          SchemaKind.Avro,
          SchemaFiles.sha256(content.getBytes(UTF_8)),
          true,
          Seq.empty,
        ),
      ),
    )
    val pinned  = config.copy(subjects = Seq(RegistrySubject.pinned("orders-value", 1)))

    Download.run(pinned).value.files shouldBe Seq(folder.resolve("orders-value-1.avsc"))
    Download.run(pinned.copy(urls = Seq("http://al:word@127.0.0.1:1/"))).value.files shouldBe
      Seq(folder.resolve("orders-value-1.avsc"))
    refused(pinned.copy(urls = Seq("http://127.0.0.1:2"))) should include("orders-value")
  }

  "The folder of the tests" should "be their own while the project keeps the usual folder" in {
    val own = folder.resolve("test-schemas")

    Download.testsFolder(folder.resolve(".").resolve("schemas"), folder.resolve("schemas"), own) shouldBe own
  }

  it should "be the folder of the project when the project sets another" in {
    val project = folder.resolve("shared")

    Download.testsFolder(project, folder.resolve("schemas"), folder.resolve("test-schemas")) shouldBe project
  }

  "The tests beside the main sources" should "have a download of their own when their folder is another" in {
    val tests = config.copy(targetFolder = folder.resolve("tests"), subjects = Seq(RegistrySubject.latest("other-value")))

    Download.beside(config, tests).value shouldBe Beside.Own
  }

  it should "use the download of the main sources when the folder and the settings are the same" in {
    val main  = config.copy(
      urls = Seq("http://a:1", "http://b:1"),
      subjects = Seq(RegistrySubject.latest("a-value"), RegistrySubject.latest("b-value")),
    )
    val tests = main.copy(urls = main.urls.reverse, subjects = main.subjects.reverse, targetFolder = folder.resolve("."))

    Download.beside(main, tests).value shouldBe Beside.Main
  }

  it should "be refused for the case of a letter when the folders differ only in it" in {
    val main   = config.copy(targetFolder = folder.resolve("schemas"), cleanup = true)
    val spelt  = main.copy(targetFolder = folder.resolve("Schemas"))
    val others = Seq(spelt, spelt.copy(subjects = Seq(RegistrySubject.latest("other-value"))))

    others.foreach { tests =>
      val reason = Download.beside(main, tests).left.value.message
      reason should include("differ only in the case")
      reason should include("Test / schemaRegistryTargetFolder")
    }
  }

  it should "be refused when the folder is shared and any setting differs" in {
    val differing = Seq(
      "subjects"       -> config.copy(subjects = Seq(RegistrySubject.latest("other-value"))),
      "no subjects"    -> config.copy(subjects = Seq.empty),
      "address"        -> config.copy(urls = Seq("http://127.0.0.1:2")),
      "property"       -> config.copy(properties = Map("schema.registry.bearer.auth.logical.cluster" -> "lsrc-1")),
      "authentication" -> config.copy(auth = Some(SchemaRegistryAuth.BasicAuth("reader", "hunter2"))),
      "cleanup"        -> config.copy(cleanup = true),
      "timeout"        -> config.copy(timeout = 6.seconds),
      "retries"        -> config.copy(retries = 1),
      "parallelism"    -> config.copy(parallelism = 1),
    )

    differing.foreach { (setting, tests) =>
      withClue(s"$setting: ") {
        val reason = Download.beside(config, tests).left.value.message
        reason should include("Test / schemaRegistryTargetFolder")
        reason should not include "hunter2"
      }
    }
  }

  it should "be refused when the folder is shared and only a secret differs" in {
    def reading(password: String, token: String) = config.copy(
      auth = Some(SchemaRegistryAuth.BasicAuth("reader", password)),
      properties = Map("bearer.auth.token" -> token),
    )

    val main = reading("first-password", "first-token")

    Seq(reading("other-password", "first-token"), reading("first-password", "other-token")).foreach { tests =>
      Download.beside(main, tests).left.value.message should include("Test / schemaRegistryTargetFolder")
    }
  }
}

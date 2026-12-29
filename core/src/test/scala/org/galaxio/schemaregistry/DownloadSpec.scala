package org.galaxio.schemaregistry

import org.scalatest.EitherValues
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.concurrent.duration.*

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
}

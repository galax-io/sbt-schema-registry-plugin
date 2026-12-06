package org.galaxio.avro

import com.fasterxml.jackson.databind.ObjectMapper
import org.scalatest.EitherValues._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.jdk.CollectionConverters._

class CacheManifestSpec extends AnyFlatSpec with Matchers {

  private val hashA = "a" * 64
  private val hashB = "b" * 64
  private val regA  = "https://registry.example:8081"

  private def entry(
      registry: String = regA,
      subject: String = "order-value",
      version: Int = 3,
      sha256: String = hashA,
      file: Option[String] = None,
  ): CacheEntry =
    CacheEntry(registry, subject, version, file.getOrElse(s"$subject-$version.avsc"), sha256)

  private def manifestOf(es: CacheEntry*): CacheManifest = CacheManifest.empty.recorded(es)

  private def rawEntry(fields: String): String =
    s"""{"schemaCache":{"format":2,"entries":[{$fields}]}}"""

  private val goodFields =
    s""""registry":"$regA","subject":"order-value","version":3,"file":"order-value-3.avsc","sha256":"$hashA""""

  "CacheManifest.entry" should "find an entry only by registry, subject and version together" in {
    val m = manifestOf(entry())
    m.entry(regA, "order-value", 3) shouldBe Some(entry())
    m.entry("https://other.example", "order-value", 3) shouldBe None
    m.entry(regA, "customer", 3) shouldBe None
    m.entry(regA, "order-value", 4) shouldBe None
  }

  "CacheManifest.recorded" should "replace entries with the same key and keep every other entry" in {
    val old      = manifestOf(entry(version = 3), entry(version = 4), entry(registry = "https://b.example", version = 3))
    val replaced = old.recorded(Seq(entry(version = 3, sha256 = hashB)))

    replaced.entry(regA, "order-value", 3).map(_.sha256) shouldBe Some(hashB)
    replaced.entry(regA, "order-value", 4) shouldBe Some(entry(version = 4))
    replaced.entry("https://b.example", "order-value", 3) shouldBe Some(entry(registry = "https://b.example", version = 3))
    replaced.entries should have size 3
  }

  "CacheManifest.empty" should "have no entries" in {
    CacheManifest.empty.entries shouldBe empty
  }

  "CacheManifest.toJson" should "round-trip through fromJson without loss" in {
    val m =
      manifestOf(entry(version = 4), entry(), entry(registry = "https://b.example"), entry(subject = "customer", version = 1))
    CacheManifest.fromJson(m.toJson).value shouldBe m
  }

  it should "write only schemaCache with format 2 and entries of exactly five fields, ordered by registry, subject, version" in {
    val json = manifestOf(entry(version = 4), entry(), entry(registry = "https://a.example")).toJson
    val tree = new ObjectMapper().readTree(json)

    tree.fieldNames().asScala.toList shouldBe List("schemaCache")
    val cache   = tree.get("schemaCache")
    cache.get("format").asInt() shouldBe 2
    val entries = cache.get("entries").elements().asScala.toList
    entries.map(e => e.fieldNames().asScala.toList).distinct shouldBe List(
      List("registry", "subject", "version", "file", "sha256"),
    )
    entries.map(e => (e.get("registry").asText(), e.get("version").asInt())) shouldBe List(
      ("https://a.example", 3),
      (regA, 3),
      (regA, 4),
    )
  }

  it should "not carry credentials of a registry address passed through registryOf" in {
    val registry = CacheManifest.registryOf("https://user:secret@registry.example:8081")
    manifestOf(entry(registry = registry)).toJson should not include "secret"
  }

  "CacheManifest.registryOf" should "tell the logical clusters behind one address apart" in {
    val one = CacheManifest.registryOf(regA, Map("bearer.auth.logical.cluster" -> "lsrc-1"))
    val two = CacheManifest.registryOf(regA, Map("bearer.auth.logical.cluster" -> "lsrc-2"))
    one should not be two
    one should not be CacheManifest.registryOf(regA)
  }

  it should "leave the address alone when no logical cluster is set" in {
    CacheManifest.registryOf(regA, Map("schema.registry.ssl.truststore.location" -> "/t.jks")) shouldBe regA
    CacheManifest.registryOf(regA, Map("bearer.auth.logical.cluster" -> "")) shouldBe regA
  }

  "CacheManifest.fromJson" should "read a 1.10.4 manifest as an empty cache without error" in {
    CacheManifest.fromJson("""{"order-value": 3}""") shouldBe Right(CacheManifest.empty)
    CacheManifest.fromJson("{}") shouldBe Right(CacheManifest.empty)
  }

  it should "fail on text that is not JSON" in {
    CacheManifest.fromJson("not json at all").left.value shouldBe a[DownloadError.ManifestParseError]
  }

  it should "fail on JSON that is not an object" in {
    CacheManifest.fromJson("[1,2]").left.value shouldBe a[DownloadError.ManifestParseError]
    CacheManifest.fromJson("").left.value shouldBe a[DownloadError.ManifestParseError]
  }

  it should "fail when schemaCache is not an object, format is not the integer 2 or entries is not an array" in {
    val bad = List(
      """{"schemaCache":[]}""",
      """{"schemaCache":{"format":1,"entries":[]}}""",
      """{"schemaCache":{"format":3,"entries":[]}}""",
      """{"schemaCache":{"format":"2","entries":[]}}""",
      """{"schemaCache":{"format":2.5,"entries":[]}}""",
      """{"schemaCache":{"entries":[]}}""",
      """{"schemaCache":{"format":2,"entries":{}}}""",
      """{"schemaCache":{"format":2}}""",
    )
    bad.foreach(json => withClue(json)(CacheManifest.fromJson(json).left.value shouldBe a[DownloadError.ManifestParseError]))
  }

  it should "read a well-formed entry" in {
    CacheManifest.fromJson(rawEntry(goodFields)).value shouldBe manifestOf(entry())
  }

  it should "drop an unreadable entry and keep the others" in {
    val bad = List(
      "42",
      "\"x\"",
      s"""{"subject":"order-value","version":3,"file":"order-value-3.avsc","sha256":"$hashA"}""",
      s""""registry":1,"subject":"order-value","version":3,"file":"order-value-3.avsc","sha256":"$hashA"""",
      s""""registry":"$regA","subject":"order-value","version":"3","file":"order-value-3.avsc","sha256":"$hashA"""",
      s""""registry":"$regA","subject":"","version":3,"file":"-3.avsc","sha256":"$hashA"""",
      s""""registry":"$regA","subject":"a/b","version":3,"file":"a/b-3.avsc","sha256":"$hashA"""",
      s""""registry":"$regA","subject":"a\\\\b","version":3,"file":"a\\\\b-3.avsc","sha256":"$hashA"""",
      s""""registry":"$regA","subject":"order-value","version":3,"file":"other-3.avsc","sha256":"$hashA"""",
      s""""registry":"$regA","subject":"order-value","version":3,"file":"order-value-3.txt","sha256":"$hashA"""",
      s""""registry":"$regA","subject":"order-value","version":3,"file":"../order-value-3.avsc","sha256":"$hashA"""",
      s""""registry":"$regA","subject":"order-value","version":3,"file":"order-value-3.avsc","sha256":"${"A" * 64}"""",
      s""""registry":"$regA","subject":"order-value","version":3,"file":"order-value-3.avsc","sha256":"${"a" * 63}"""",
    )
    bad.foreach { raw =>
      val body = if (raw.startsWith("\"registry\"")) s"{$raw}" else raw
      val json = s"""{"schemaCache":{"format":2,"entries":[$body,{$goodFields}]}}"""
      withClue(raw)(CacheManifest.fromJson(json).value shouldBe manifestOf(entry()))
    }
  }

  it should "accept the other schema file extensions of a subject" in {
    val fields =
      s""""registry":"$regA","subject":"events","version":2,"file":"events-2.proto","sha256":"$hashA""""
    CacheManifest.fromJson(rawEntry(fields)).value.entry(regA, "events", 2).map(_.file) shouldBe Some("events-2.proto")
  }

  it should "let the last of two entries with the same key win" in {
    val other = goodFields.replace(hashA, hashB)
    val json  = s"""{"schemaCache":{"format":2,"entries":[{$goodFields},{$other}]}}"""
    CacheManifest.fromJson(json).value.entry(regA, "order-value", 3).map(_.sha256) shouldBe Some(hashB)
  }

  "CacheManifest.registryOf" should "strip userinfo and nothing else" in {
    CacheManifest.registryOf("https://user:secret@registry.example:8081") shouldBe "https://registry.example:8081"
    CacheManifest.registryOf(
      "http://a:b@h1.example:8081,http://h2.example:8081",
    ) shouldBe "http://h1.example:8081,http://h2.example:8081"
    CacheManifest.registryOf("http://localhost:8081/") shouldBe "http://localhost:8081/"
    CacheManifest.registryOf("") shouldBe ""
  }

  it should "strip userinfo from the authority of each address and leave the path alone" in {
    CacheManifest.registryOf("http://proxy.example/route://tenant-a@shared/sr") shouldBe
      "http://proxy.example/route://tenant-a@shared/sr"
    CacheManifest.registryOf("http://h1.example:8081, http://u@h2.example/p?next=http://v@h3.example") shouldBe
      "http://h1.example:8081, http://h2.example/p?next=http://v@h3.example"
    CacheManifest.registryOf("http://u@h1.example") shouldBe "http://h1.example"
  }
}

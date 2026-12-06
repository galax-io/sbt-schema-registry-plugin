package org.galaxio.avro

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.io.IOException
import java.nio.file.{Path, Paths}
import scala.collection.mutable.ListBuffer

class CachePlannerSpec extends AnyFlatSpec with Matchers {

  private val registry = "https://registry.example:8081"
  private val folder   = Paths.get("/target/avro")
  private val hash     = "a" * 64
  private val other    = "b" * 64

  private def entry(subject: String, version: Int, sha: String = hash, reg: String = registry): CacheEntry =
    CacheEntry(reg, subject, version, s"$subject-$version.avsc", sha)

  private def cacheOf(es: CacheEntry*): CacheManifest = CacheManifest.empty.recorded(es)

  private val noLatest: String => Either[DownloadError, Int] =
    s => Left(DownloadError.SchemaFetchFailed(s, new IOException("must not ask")))

  private def digests(files: (String, FileDigest)*): Path => FileDigest = {
    val byName = files.toMap
    path => byName.getOrElse(path.getFileName.toString, FileDigest.Missing)
  }

  private def plan(
      cache: CacheManifest,
      subjects: List[RegistrySubject],
      latest: String => Either[DownloadError, Int] = noLatest,
      digest: Path => FileDigest = digests(),
  ): List[DownloadDecision] =
    CachePlanner.plan(cache, registry, subjects, folder, latest, digest)

  private val pinned3 = RegistrySubject.Pinned("order-value", 3)

  "CachePlanner.plan" should "download a pinned version that has no cache entry" in {
    plan(CacheManifest.empty, List(pinned3)) shouldBe List(
      DownloadDecision.Download(pinned3, "v3: no verified cache entry", Some(3)),
    )
  }

  it should "skip a pinned version whose file hashes to the recorded SHA-256" in {
    val d = digests("order-value-3.avsc" -> FileDigest.Digest(hash))
    plan(cacheOf(entry("order-value", 3)), List(pinned3), digest = d) shouldBe List(DownloadDecision.Skip("order-value", 3))
  }

  it should "download again when the recorded file is missing" in {
    plan(cacheOf(entry("order-value", 3)), List(pinned3), digest = digests("order-value-3.avsc" -> FileDigest.Missing)) shouldBe
      List(DownloadDecision.Download(pinned3, "v3: cached file order-value-3.avsc is missing", Some(3)))
  }

  it should "download again when the recorded file cannot be read, naming the cause" in {
    val d = digests("order-value-3.avsc" -> FileDigest.Unreadable(new IOException("Permission denied")))
    plan(cacheOf(entry("order-value", 3)), List(pinned3), digest = d) shouldBe
      List(
        DownloadDecision.Download(pinned3, "v3: cached file order-value-3.avsc could not be read: Permission denied", Some(3)),
      )
  }

  it should "download again when the file hash differs from the record" in {
    val d = digests("order-value-3.avsc" -> FileDigest.Digest(other))
    plan(cacheOf(entry("order-value", 3)), List(pinned3), digest = d) shouldBe
      List(DownloadDecision.Download(pinned3, "v3: cached file order-value-3.avsc does not match its SHA-256", Some(3)))
  }

  it should "not take an entry of another registry or another version as confirmation" in {
    val cache = cacheOf(entry("order-value", 3, reg = "https://other.example"), entry("order-value", 4))
    val d     = digests("order-value-3.avsc" -> FileDigest.Digest(hash), "order-value-4.avsc" -> FileDigest.Digest(hash))
    plan(cache, List(pinned3), digest = d) shouldBe
      List(DownloadDecision.Download(pinned3, "v3: no verified cache entry", Some(3)))
  }

  it should "ask the registry for the number of a latest subject before looking at the cache" in {
    val latest = RegistrySubject.Latest("order-value")
    val d      = digests("order-value-4.avsc" -> FileDigest.Digest(hash))
    val cache  = cacheOf(entry("order-value", 3), entry("order-value", 4))

    plan(cache, List(latest), latest = _ => Right(4), digest = d) shouldBe List(DownloadDecision.Skip("order-value", 4))
    plan(cacheOf(entry("order-value", 3)), List(latest), latest = _ => Right(4), digest = d) shouldBe
      List(DownloadDecision.Download(latest, "v4: no verified cache entry", Some(4)))
  }

  it should "download a latest subject without a number and ignore the cache when the registry gives none" in {
    val latest = RegistrySubject.Latest("order-value")
    val cache  = cacheOf(entry("order-value", 3))
    val d      = digests("order-value-3.avsc" -> FileDigest.Digest(hash))
    val failed = (s: String) => Left(DownloadError.SchemaFetchFailed(s, new IOException("down")))

    plan(cache, List(latest), latest = failed, digest = d) shouldBe
      List(DownloadDecision.Download(latest, "version check failed, re-downloading"))
  }

  it should "not ask the registry for pinned subjects" in {
    val asked = ListBuffer.empty[String]
    plan(CacheManifest.empty, List(pinned3), latest = s => { asked += s; Right(9) })
    asked shouldBe empty
  }

  it should "read a file only when the cache has an entry for it" in {
    val read = ListBuffer.empty[Path]
    val d    = (p: Path) => { read += p; FileDigest.Digest(hash) }
    plan(cacheOf(entry("order-value", 3)), List(pinned3, RegistrySubject.Pinned("customer", 1)), digest = d)
    read.toList shouldBe List(folder.resolve("order-value-3.avsc"))
  }

  it should "answer in the order of the subjects" in {
    val subjects = List(RegistrySubject.Pinned("b", 1), RegistrySubject.Pinned("a", 2), RegistrySubject.Pinned("c", 3))
    plan(CacheManifest.empty, subjects).collect { case DownloadDecision.Download(s, _, _) => s } shouldBe subjects
  }
}

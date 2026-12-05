package org.galaxio.avro

import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.{JsonNode, ObjectMapper}

import scala.jdk.CollectionConverters._
import scala.util.Try

/** The identity of a cached schema file: registry, subject and version. */
private[avro] final case class CacheKey(registry: String, subject: String, version: Int)

/** A schema file written by a download run. `file` is the file name inside the target folder; `sha256` is the SHA-256 of the
  * bytes handed to `Files.write`.
  */
private[avro] final case class CacheEntry(registry: String, subject: String, version: Int, file: String, sha256: String) {
  def key: CacheKey = CacheKey(registry, subject, version)
}

/** The incremental cache of `schemaRegistryDownload`, keyed by registry, subject and version. Records are only added or
  * replaced; nothing is cleaned.
  */
private[avro] final case class CacheManifest(entries: Map[CacheKey, CacheEntry]) {

  def entry(registry: String, subject: String, version: Int): Option[CacheEntry] =
    entries.get(CacheKey(registry, subject, version))

  def recorded(saved: Seq[CacheEntry]): CacheManifest =
    copy(entries = entries ++ saved.map(e => e.key -> e))

  def toJson: String = {
    val mapper  = new ObjectMapper()
    val array   = mapper.createArrayNode()
    entries.values.toList.sortBy(e => (e.registry, e.subject, e.version)).foreach { e =>
      array
        .addObject()
        .put("registry", e.registry)
        .put("subject", e.subject)
        .put("version", e.version)
        .put("file", e.file)
        .put("sha256", e.sha256)
    }
    val root    = mapper.createObjectNode()
    val section = root.putObject(CacheManifest.SectionName)
    section.put("format", CacheManifest.Format)
    section.set[ArrayNode]("entries", array)
    mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root)
  }
}

private[avro] object CacheManifest {
  val empty: CacheManifest = CacheManifest(Map.empty)

  private[avro] val SectionName = "schemaCache"
  private[avro] val Format      = 2

  private val Sha256Pattern = "[0-9a-f]{64}".r.pattern
  private val Extensions    = SchemaType.values.map(_.extension).toSet

  /** `userinfo@` of an authority at the head of the value or of a next address of a comma-separated list; a `://` further into
    * an address is part of its path or query.
    */
  private val UserInfo = "(^|,)(\\s*[A-Za-z][A-Za-z0-9+.-]*://)[^/?#]*@"

  /** Client settings that pick another registry behind the same address: Confluent Cloud's logical cluster. */
  private val RegistrySelectors = Seq("bearer.auth.logical.cluster")

  /** The registry address without `userinfo@`; no other normalisation. */
  def registryOf(url: String): String = url.replaceAll(UserInfo, "$1$2")

  /** The registry address as [[registryOf]], followed by the client settings that pick another registry behind it. */
  def registryOf(url: String, properties: Map[String, String]): String =
    registryOf(url) + RegistrySelectors.flatMap(k => properties.get(k).filter(_.nonEmpty).map(v => s"#$k=$v")).mkString

  def fromJson(json: String): Either[DownloadError, CacheManifest] =
    Try {
      val tree = new ObjectMapper().readTree(json)
      if (tree == null || !tree.isObject) throw new IllegalArgumentException("Expected JSON object")
      Option(tree.get(SectionName)).fold(empty)(readSection)
    }.toEither.left.map(DownloadError.ManifestParseError(_))

  private def readSection(section: JsonNode): CacheManifest = {
    val format  = Option(section.get("format"))
    val entries = Option(section.get("entries"))
    if (!section.isObject) throw new IllegalArgumentException(s"Expected $SectionName to be an object")
    if (!format.exists(f => f.isInt && f.asInt() == Format))
      throw new IllegalArgumentException(s"Unsupported $SectionName format")
    if (!entries.exists(_.isArray)) throw new IllegalArgumentException(s"Expected $SectionName.entries to be an array")
    empty.recorded(entries.get.elements().asScala.flatMap(readEntry).toList)
  }

  private def readEntry(node: JsonNode): Option[CacheEntry] = {
    def text(name: String): Option[String] = Option(node.get(name)).filter(_.isTextual).map(_.asText())
    def number(name: String): Option[Int]  = Option(node.get(name)).filter(_.isInt).map(_.asInt())
    if (!node.isObject) None
    else
      for {
        registry <- text("registry")
        subject  <- text("subject").filter(s => s.nonEmpty && !s.contains('/') && !s.contains('\\'))
        version  <- number("version")
        file     <- text("file").filter(f => Extensions.exists(ext => f == s"$subject-$version.$ext"))
        sha256   <- text("sha256").filter(Sha256Pattern.matcher(_).matches())
      } yield CacheEntry(registry, subject, version, file, sha256)
  }
}

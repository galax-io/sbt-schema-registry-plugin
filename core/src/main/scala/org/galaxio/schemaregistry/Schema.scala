package org.galaxio.schemaregistry

import java.util.Locale

/** The type of a schema, with the extension of its file. */
enum SchemaKind(val extension: String) {
  case Avro     extends SchemaKind("avsc")
  case Protobuf extends SchemaKind("proto")
  case Json     extends SchemaKind("json")
}

object SchemaKind {

  /** The type the registry names; no name means Avro. */
  def fromRegistry(name: Option[String]): Either[String, SchemaKind] =
    name.filter(_.nonEmpty).map(_.toUpperCase(Locale.ROOT)) match {
      case None | Some("AVRO") => Right(Avro)
      case Some("PROTOBUF")    => Right(Protobuf)
      case Some("JSON")        => Right(Json)
      case Some(other)         => Left(s"unknown schema type: $other")
    }
}

/** One version of one subject. */
final case class SubjectVersion(subject: String, version: Int)

/** A schema as the registry holds it, with the schemas it refers to. */
final case class Schema(
    subject: String,
    version: Int,
    kind: SchemaKind,
    body: String,
    references: Seq[SubjectVersion],
) {

  def key: SubjectVersion = SubjectVersion(subject, version)

  /** The name of the schema's file in the folder of the plugin. */
  def fileName: String = SchemaFileName(key, kind)
}

/** The name of the file of one version of a subject, written so that Windows accepts it: each of `<>:"|?*` is `_xXX`, as the
  * Maven plugin of Confluent writes them, and so is the first character when the part of the name before the first dot would be
  * a device. An `_` that would read as the start of such a code is `_x5F`, so two subjects never get one file.
  */
private object SchemaFileName {
  private val refused = "<>:\"|?*"
  private val mimic   = "_(?=[xX]\\p{XDigit}{2})"
  private val devices =
    Set("con", "prn", "aux", "nul") ++ Seq("com", "lpt").flatMap(port => "123456789\u00b9\u00b2\u00b3".map(n => s"$port$n"))

  def apply(key: SubjectVersion, kind: SchemaKind): String = {
    val subject = key.subject
      .replaceAll(mimic, escaped('_'))
      .flatMap(char => if (refused.contains(char)) escaped(char) else char.toString)
    val name    = s"$subject-${key.version}.${kind.extension}"
    if (devices(name.takeWhile(_ != '.').stripTrailing.toLowerCase(Locale.ROOT))) name.take(1).flatMap(escaped) + name.drop(1)
    else name
  }

  private def escaped(char: Char): String = f"_x${char.toInt}%02X"
}

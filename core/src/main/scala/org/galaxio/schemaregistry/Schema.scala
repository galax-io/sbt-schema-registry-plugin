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
    references: Seq[Reference],
) {

  def key: SubjectVersion = SubjectVersion(subject, version)

  /** The versions this schema refers to, whatever it calls them. */
  def referred: Seq[SubjectVersion] = references.map(to => SubjectVersion(to.subject, to.version))

  /** The name of the schema's file in the folder of the plugin. */
  def fileName: String = SchemaFileName(key, kind)
}

/** The name of the file of one version of a subject, written so that Windows accepts it: each of `<>:"|?*` is `_xXX`, as the
  * Maven plugin of Confluent writes all of them but `*`, and so is the first character when the part of the name before the
  * first dot would be a device. An `_` that would read as the start of a code written here is `_x5F`, so two subjects never get
  * one file. The `x` keeps the class names that `protoc` derives from a file name from starting with a digit.
  */
private object SchemaFileName {
  private val refused = "<>:\"|?*"
  private val devices =
    Set("con", "prn", "aux", "nul") ++ Seq("com", "lpt").flatMap(port => "123456789\u00b9\u00b2\u00b3".map(n => s"$port$n"))

  private val mimic = {
    val firsts  = devices.map(_.take(1)).mkString
    val written = (refused + "_" + firsts + firsts.toUpperCase(Locale.ROOT)).map(code).distinct
    s"_(?=[xX](?i:${written.mkString("|")}))".r
  }

  private val underscore = escaped('_')

  def apply(key: SubjectVersion, kind: SchemaKind): String = {
    val subject = mimic
      .replaceAllIn(key.subject, underscore)
      .flatMap(char => if (refused.contains(char)) escaped(char) else char.toString)
    val name    = s"$subject-${key.version}.${kind.extension}"
    if (devices(name.takeWhile(_ != '.').stripTrailing.toLowerCase(Locale.ROOT))) name.take(1).flatMap(escaped) + name.drop(1)
    else name
  }

  private def code(char: Char): String    = f"${char.toInt}%02X"
  private def escaped(char: Char): String = s"_x${code(char)}"
}

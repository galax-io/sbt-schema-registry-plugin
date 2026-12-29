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
  def fileName: String = s"$subject-$version.${kind.extension}"
}

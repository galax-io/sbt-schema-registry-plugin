package org.galaxio.schemaregistry

import java.io.File

/** A schema another one names: a version that the registry holds, or, without a version, a registration of the same list. */
final case class SchemaReference(name: String, subject: String, version: Option[Int])

object SchemaReference {
  def apply(name: String, subject: String): SchemaReference               = SchemaReference(name, subject, None)
  def apply(name: String, subject: String, version: Int): SchemaReference = SchemaReference(name, subject, Some(version))
}

/** One schema a build publishes. Without `kind` the extension of the file names the type; without `normalize` the setting of
  * the project holds.
  */
final case class SchemaRegistration(
    subject: String,
    file: File,
    references: Seq[SchemaReference] = Seq.empty,
    kind: Option[SchemaKind] = None,
    normalize: Option[Boolean] = None,
)

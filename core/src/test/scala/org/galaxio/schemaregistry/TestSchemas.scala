package org.galaxio.schemaregistry

/** Schemas for the tests of the logic: the body only has to differ from version to version. */
object TestSchemas {
  def schema(subject: String, version: Int, references: (String, Int)*): Schema =
    Schema(subject, version, SchemaKind.Avro, s"body of $subject $version", references.map((to, at) => Reference(to, to, at)))
}

package org.galaxio.schemaregistry

/** A reference as the registry takes it. */
final case class Reference(name: String, subject: String, version: Int)

/** A schema to publish under a subject. */
final case class Draft(kind: SchemaKind, body: String, references: Seq[Reference], normalize: Boolean)

/** What the registry gave a written schema; a registry older than 8 names no version. */
final case class Registered(id: Int, version: Option[Int])

/** What the registry knows of a schema under a subject. */
enum Found {
  case Version(id: Int, version: Int)
  case Unregistered
  case NoSubject
}

/** A registry that takes schemas. */
trait PublishingRegistry extends Registry {
  def register(subject: String, draft: Draft): Either[RegistryError, Registered]

  def find(subject: String, draft: Draft): Either[RegistryError, Found]

  /** Why the schema cannot follow the versions that the compatibility level of the subject names; nothing when it can. */
  def check(subject: String, draft: Draft): Either[RegistryError, Seq[String]]
}

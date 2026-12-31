package org.galaxio.schemaregistry

/** A registry whose subjects can be looked over. */
trait AdministeredRegistry extends Registry {

  /** The versions of a subject, with the soft-deleted ones when `deleted`; none when the registry does not have it. */
  def versions(subject: String, deleted: Boolean): Either[RegistryError, Seq[Int]]

  /** The level set for a subject, or for the registry or the context of its address when no subject is named; nothing when none
    * is set there.
    */
  def level(subject: Option[String]): Either[RegistryError, Option[String]]

  /** Writes the level of a subject, or of the registry or the context of its address when no subject is named. */
  def setLevel(subject: Option[String], level: CompatibilityLevel): Either[RegistryError, Unit]
}

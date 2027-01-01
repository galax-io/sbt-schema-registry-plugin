package org.galaxio.schemaregistry

/** What the registry did when asked to delete. A refusal that asks for the other kind of deletion deletes nothing. */
enum Deleted {

  /** The versions that were deleted; none are named when the answer was lost and the registry no longer holds them. */
  case Versions(numbers: Seq[Int])

  /** A deletion for good was asked of what is not soft-deleted yet. */
  case StillLive(reason: String)

  /** A soft deletion was asked of what is soft-deleted already. */
  case SoftAlready(reason: String)
}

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

  /** Deletes a subject, or one of its versions when one is named, softly unless `permanent`. */
  def delete(subject: String, version: Option[Int], permanent: Boolean): Either[RegistryError, Deleted]
}

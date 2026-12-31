package org.galaxio.schemaregistry

/** Why the registry did not answer. Neither the message nor the cause holds a secret. */
sealed trait RegistryError {
  def message: String
  def cause: Option[Throwable]
}

object RegistryError {

  /** A failure that may pass: the network, `429` or `5xx`. */
  final case class Transient(message: String, cause: Option[Throwable] = None) extends RegistryError

  /** A failure that another attempt would repeat. */
  final case class Permanent(message: String, cause: Option[Throwable] = None) extends RegistryError

  /** The deadline of the request has passed. */
  final case class TimedOut(message: String, cause: Option[Throwable] = None) extends RegistryError
}

/** The only way to the schema registry. */
trait Registry extends AutoCloseable {
  def version(subject: String, version: Int): Either[RegistryError, Schema]

  def latest(subject: String): Either[RegistryError, Schema]

  def subjects(): Either[RegistryError, Seq[String]]
}

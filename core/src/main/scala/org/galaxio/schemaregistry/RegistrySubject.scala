package org.galaxio.schemaregistry

import java.util.regex.Pattern
import scala.util.Try

/** What a build asks the registry for: one pinned version, the latest version, or every subject a pattern matches. */
enum RegistrySubject {
  case Pinned(name: String, version: Int)
  case Latest(name: String)
  case Matching(regex: String)
}

object RegistrySubject {
  def pinned(name: String, version: Int): RegistrySubject = Pinned(name, version)

  def latest(name: String): RegistrySubject = Latest(name)

  def matching(regex: String): RegistrySubject = Matching(regex)

  /** The subject itself, or why it cannot be asked for. */
  def validate(subject: RegistrySubject): Either[String, RegistrySubject] = {
    val checked = subject match {
      case Pinned(name, version) =>
        validName(name).filterOrElse(_ => version >= 1, s"the version of $name must be 1 or more, not $version")
      case Latest(name)          => validName(name)
      case Matching(regex)       =>
        Try(Pattern.compile(regex)).toEither.left.map(_ => s"not a regular expression: $regex")
    }
    checked.map(_ => subject)
  }

  private val pathSteps = Set(".", "..")

  /** A subject name that can name a file inside the folder of the plugin and a segment of an address, or why it cannot. */
  def validName(name: String): Either[String, String] =
    Either.cond(
      name.nonEmpty && !pathSteps(name) && !name.exists(char => char == '/' || char == '\\' || char.isControl),
      name,
      s"not a subject name: '${name.map(char => if (char.isControl) '?' else char)}'",
    )
}

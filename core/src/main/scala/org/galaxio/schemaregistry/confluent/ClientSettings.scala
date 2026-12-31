package org.galaxio.schemaregistry
package confluent

import java.net.URLDecoder
import java.nio.charset.StandardCharsets.UTF_8
import scala.concurrent.duration.*
import scala.util.Try

/** What the Confluent client is built from: the addresses without logins, its settings, its socket timeouts and the texts that
  * no message may show. A client with no settings is not configured and takes the TLS settings of the JVM.
  */
final case class ClientSettings(
    urls: Seq[String],
    configs: Map[String, String],
    connectTimeout: FiniteDuration,
    readTimeout: FiniteDuration,
    secrets: Seq[String],
) {

  def redact(text: String): String = secrets.foldLeft(text)(_.replace(_, "***"))

  override def toString: String = s"ClientSettings(${urls.mkString(",")})"
}

object ClientSettings {

  private val Namespace   = "schema.registry."
  private val Retries     = "max.retries"
  private val Connect     = "http.connect.timeout.ms"
  private val Read        = "http.read.timeout.ms"
  private val ConnectMost = 10.seconds
  private val HostCheck   = "ssl.endpoint.identification.algorithm"
  private val UserInfo    = "user.info"
  private val Secret      = Seq("password", UserInfo, "secret", "token", "keystore.key", "private.key", "jaas.config")

  private final case class Login(auth: SchemaRegistryAuth, written: String)

  private val Address =
    """((?:[a-zA-Z][a-zA-Z0-9+.-]*://)?+)(?:([^/?#]*)@)?((?:\[[^\]]*\]|[^/?#:@\[\]]*)(?::[0-9]*)?(?:[/?#].*)?)""".r

  private val bare: String => String = _.stripPrefix(Namespace)

  private[schemaregistry] def holdsSecret(key: String): Boolean = Secret.exists(bare(key).contains)

  /** The properties as they may be written to a log. */
  private[schemaregistry] def shown(properties: Map[String, String]): Map[String, String] =
    properties.map { case (key, value) => key -> (if (holdsSecret(key)) "***" else value) }

  /** An address in its parts: the scheme, the login when it has one and the rest, which holds no `@`. A password that was not
    * percent-encoded can end the authority early and leave its tail in the rest, so such an address has no parts.
    */
  private def split(url: String): Option[(String, Option[String], String)] =
    url.trim match {
      case Address(scheme, login, rest) if !rest.contains('@') => Some((scheme, Option(login), rest))
      case _                                                   => None
    }

  private[schemaregistry] def withoutLogin(url: String): String =
    split(url).fold(url) { case (scheme, _, rest) => scheme + rest }

  private[schemaregistry] def masked(url: String): String =
    split(url).fold("***") { case (scheme, login, rest) => scheme + login.fold("")(_ => "***@") + rest }

  def from(
      urls: Seq[String],
      auth: Option[SchemaRegistryAuth],
      properties: Map[String, String],
      timeout: FiniteDuration,
  ): Either[String, ClientSettings] = {
    val (taken, kept) = properties.partition { case (key, _) => Set(Retries, Connect, Read).contains(bare(key)) }
    val share         = (timeout / urls.size.max(1).toLong).max(1.milli)

    for {
      addresses <- parsed(urls)
      written    = addresses.flatMap { case (_, login) => login }
      logins     = written.map(_.auth).distinct
      _         <- Either.cond(logins.sizeIs <= 1, (), "the addresses of schemaRegistryUrls have different logins")
      _         <- Either.cond(
                     logins.isEmpty || !kept.keys.exists(bare(_).startsWith("bearer.auth.")),
                     (),
                     "an address of schemaRegistryUrls has a login, which cannot be used with bearer.auth.* properties",
                   )
      connect   <- shortest(taken, Connect, share.min(ConnectMost))
      read      <- shortest(taken, Read, share)
    } yield {
      val addressed = addresses.map { case (address, _) => address }
      val hidden    = secrets(auth.toSeq ++ logins, written.map(_.written), properties)
      ClientSettings(addressed, configured(auth.orElse(logins.headOption), kept), connect, read, hidden)
    }
  }

  private def secrets(auths: Seq[SchemaRegistryAuth], written: Seq[String], properties: Map[String, String]): Seq[String] = {
    val passwords = auths.map { case SchemaRegistryAuth.BasicAuth(_, password) => password }
    val values    = properties.toSeq.flatMap {
      case (key, value) if bare(key).endsWith(UserInfo) => Seq(value, value.dropWhile(_ != ':').drop(1))
      case (key, value) if holdsSecret(key)             => Seq(value)
      case _                                            => Seq.empty
    }

    (passwords ++ written ++ values).filter(_.nonEmpty).distinct.sortBy(-_.length)
  }

  private def parsed(urls: Seq[String]): Either[String, Seq[(String, Option[Login])]] =
    urls.foldLeft[Either[String, Vector[(String, Option[Login])]]](Right(Vector.empty)) { (done, url) =>
      for {
        sofar <- done
        next  <- address(url)
      } yield sofar :+ next
    }

  private def address(url: String): Either[String, (String, Option[Login])] = {
    val refused = "an address of schemaRegistryUrls cannot be read: percent-encode the login in it"

    split(url).toRight(refused).flatMap {
      case (scheme, None, rest)        => Right((scheme + rest, None))
      case (scheme, Some(found), rest) => login(found).toRight(refused).map(read => (scheme + rest, Some(read)))
    }
  }

  private def login(userInfo: String): Option[Login] = {
    val (user, rest) = userInfo.span(_ != ':')
    val written      = rest.drop(1)
    Try(Login(SchemaRegistryAuth.BasicAuth(decoded(user), decoded(written)), written)).toOption
  }

  private def decoded(text: String): String = URLDecoder.decode(text.replace("+", "%2B"), UTF_8)

  private def configured(auth: Option[SchemaRegistryAuth], kept: Map[String, String]): Map[String, String] = {
    val authenticated = auth.fold(kept) { case SchemaRegistryAuth.BasicAuth(user, password) =>
      kept.filterNot { case (key, _) => bare(key).startsWith("basic.auth.") } ++
        Map("basic.auth.credentials.source" -> "USER_INFO", "basic.auth.user.info" -> s"$user:$password")
    }

    if (authenticated.isEmpty) authenticated
    else {
      val chosen = authenticated.get(Namespace + HostCheck).orElse(authenticated.get(HostCheck)).getOrElse("https")
      (authenticated - HostCheck).updated(Namespace + HostCheck, chosen).updated(Retries, "0")
    }
  }

  private def shortest(taken: Map[String, String], name: String, ours: FiniteDuration): Either[String, FiniteDuration] = {
    val named = taken.toSeq.collect { case (key, value) if bare(key) == name => (key, value) }

    named.foldLeft[Either[String, FiniteDuration]](Right(ours)) { case (shortest, (key, value)) =>
      for {
        sofar  <- shortest
        millis <- value.trim.toIntOption.filter(_ > 0).toRight(s"$key must be a positive number of milliseconds")
      } yield sofar.min(millis.millis)
    }
  }
}

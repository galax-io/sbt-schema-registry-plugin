package org.galaxio.schemaregistry
package confluent

import java.net.{URI, URLDecoder}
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

  /** Where the client asks for its token, when it takes one by OAuth at one http or https address. */
  def tokenAddress: Option[String] =
    ClientSettings
      .property(configs, ClientSettings.Source)
      .filter(_.equalsIgnoreCase(ClientSettings.OAuthSource))
      .flatMap(_ => ClientSettings.property(configs, ClientSettings.Issuer))
      .filter(ClientSettings.web)

  /** `text` without the secrets of the build and without `issued`, the tokens that the client got by itself. */
  def redact(text: String, issued: Iterable[String] = Seq.empty): String = ClientSettings.starred(text, secrets ++ issued)

  /** A subject as `build.sbt` writes it: under a context in the address the registry answers with the context in the name, and
    * takes the name without it.
    */
  def unqualified(name: String): String =
    urls.headOption.flatMap(ClientSettings.context).fold(name)(context => name.stripPrefix(s":$context:"))

  override def toString: String = s"ClientSettings(${urls.mkString(",")})"
}

object ClientSettings {

  private val Namespace   = "schema.registry."
  private val Bearer      = "bearer.auth."
  private val Source      = "bearer.auth.credentials.source"
  private val Issuer      = "bearer.auth.issuer.endpoint.url"
  private val OAuthSource = "OAUTHBEARER"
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

  private val Server = """(\[[^\]]*\]|[^:\[\]%]+)(:[0-9]*)?""".r

  private val bare: String => String = _.stripPrefix(Namespace)

  private[schemaregistry] def holdsSecret(key: String): Boolean = Secret.exists(bare(key).contains)

  private def property(properties: Map[String, String], key: String): Option[String] =
    properties.get(Namespace + key).orElse(properties.get(key))

  /** `text` with every stretch that a secret covers starred, also where one secret is part of another or overlaps it. */
  private def starred(text: String, secrets: Iterable[String]): String = {
    val covered = secrets.toSeq.filter(_.nonEmpty).flatMap { secret =>
      Iterator
        .iterate(text.indexOf(secret))(from => text.indexOf(secret, from + 1))
        .takeWhile(_ >= 0)
        .map(from => (from, from + secret.length))
    }
    val merged  = covered.sorted.foldLeft(Vector.empty[(Int, Int)]) {
      case (done :+ ((start, end)), (from, to)) if from < end => done :+ ((start, end.max(to)))
      case (done, next)                                       => done :+ next
    }

    merged.foldRight(text) { case ((from, to), rest) => rest.substring(0, from) + "***" + rest.substring(to) }
  }

  /** The properties as they may be written to a log. */
  private[schemaregistry] def shown(properties: Map[String, String]): Map[String, String] =
    properties.map { case (key, value) =>
      key -> (if (holdsSecret(key)) "***"
              else if (bare(key) == Issuer) shownTokenAddress(value)
              else if (value.contains('@')) masked(value)
              else value)
    }

  /** A token address as it may be written to a log: one that does not read as an address may hold a password anywhere. */
  private[schemaregistry] def shownTokenAddress(address: String): String =
    if (web(withoutLogin(address))) masked(address) else "***"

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

  private val Context = ".*/contexts/([^/]+)/*".r

  /** The context that an address names, as it stands in the names of its subjects: `.dev`. The default one names none. */
  private def context(url: String): Option[String] =
    Try(URI.create(url).getRawPath).toOption.collect { case Context(written) =>
      "." + decoded(written).stripPrefix(":").stripSuffix(":").stripPrefix(".")
    }
      .filterNot(_ == ".")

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
                     addresses.map { case (address, _) => context(address) }.distinct.sizeIs <= 1,
                     (),
                     "the addresses of schemaRegistryUrls name different contexts",
                   )
      _         <- auth.fold[Either[String, Unit]](Right(()))(usable)
      _         <- kept
                     .filterNot(_ => auth.exists(isOAuth))
                     .collect { case (key, value) if bare(key) == Issuer => value }
                     .foldLeft[Either[String, Unit]](Right(())) { (done, address) =>
                       done.flatMap(_ =>
                         tokenAddressRead(
                           address,
                           "in schemaRegistryProperties",
                           "as bearer.auth.client.id and bearer.auth.client.secret",
                         ),
                       )
                     }
      _         <- Either.cond(
                     logins.isEmpty || !(auth.exists(isBearer) || kept.keys.exists(bare(_).startsWith(Bearer))),
                     (),
                     "an address of schemaRegistryUrls has a login, which cannot be used with a bearer token, OAuth " +
                       "or bearer.auth.* properties",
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
    val passwords = auths.map {
      case SchemaRegistryAuth.BasicAuth(_, password)       => password
      case SchemaRegistryAuth.BearerToken(token)           => token
      case SchemaRegistryAuth.OAuth(_, _, secret, _, _, _) => secret
    }
    val values    = properties.toSeq.flatMap {
      case (key, value) if bare(key).endsWith(UserInfo) => Seq(value, value.dropWhile(_ != ':').drop(1))
      case (key, value) if holdsSecret(key)             => Seq(value)
      case _                                            => Seq.empty
    }

    (passwords ++ written ++ values).filter(_.nonEmpty).distinct.sortBy(-_.length)
  }

  private val isOAuth: SchemaRegistryAuth => Boolean = {
    case SchemaRegistryAuth.OAuth(_, _, _, _, _, _)                             => true
    case SchemaRegistryAuth.BasicAuth(_, _) | SchemaRegistryAuth.BearerToken(_) => false
  }

  private val isBearer: SchemaRegistryAuth => Boolean = {
    case SchemaRegistryAuth.BasicAuth(_, _)                                             => false
    case SchemaRegistryAuth.BearerToken(_) | SchemaRegistryAuth.OAuth(_, _, _, _, _, _) => true
  }

  /** Why the authentication of the build cannot work, without any request and without its secret. */
  private def usable(auth: SchemaRegistryAuth): Either[String, Unit] =
    auth match {
      case SchemaRegistryAuth.BasicAuth(_, _)                                       => Right(())
      case SchemaRegistryAuth.BearerToken(token)                                    =>
        Either.cond(
          token.nonEmpty && !token.exists(char => char.isWhitespace || char.isControl),
          (),
          "schemaRegistryAuth has a bearer token that is empty or has a space",
        )
      case SchemaRegistryAuth.OAuth(endpoint, client, secret, scope, cluster, pool) =>
        for {
          _ <- tokenAddressRead(endpoint, "of schemaRegistryAuth", "as the client id and secret")
          _ <- Either.cond(client.nonEmpty, (), "schemaRegistryAuth has an empty client id")
          _ <- Either.cond(secret.nonEmpty, (), "schemaRegistryAuth has an empty client secret")
          _ <- Seq("scope" -> scope, "logical cluster" -> cluster, "identity pool id" -> pool).collectFirst {
                 case (name, Some(value)) if value.exists(_.isControl) => name
               }
                 .map(name => s"the $name of schemaRegistryAuth has a control character")
                 .toLeft(())
        } yield ()
    }

  /** Why the token address written `where` cannot be used, without repeating it: it may hold a password. */
  private def tokenAddressRead(address: String, where: String, login: String): Either[String, Unit] =
    for {
      _ <- Either.cond(
             !address.contains('@'),
             (),
             s"the token address $where has an @: a login in it is not sent, so give it $login; an @ in its path is " +
               "written as %40",
           )
      _ <- Either.cond(
             web(address),
             (),
             s"the token address $where is not one http or https address with a server, an optional port and no login",
           )
    } yield ()

  /** One address that Kafka's list can hold: that list is split at commas. */
  private def web(address: String): Boolean =
    !address.exists(char => char == ',' || char == '@' || char.isWhitespace || char.isControl) &&
      Try(URI.create(address)).toOption.exists { uri =>
        Option(uri.getScheme).exists(scheme => scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https")) &&
        Option(uri.getRawAuthority).exists(Server.matches)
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
    def replaced(ours: Map[String, String]): Map[String, String] =
      kept.filterNot { case (key, _) => ours.contains(bare(key)) } ++ ours

    val authenticated = auth.fold(kept) {
      case SchemaRegistryAuth.BasicAuth(user, password)                             =>
        kept.filterNot { case (key, _) => bare(key).startsWith("basic.auth.") } ++
          Map("basic.auth.credentials.source" -> "USER_INFO", "basic.auth.user.info" -> s"$user:$password")
      case SchemaRegistryAuth.BearerToken(token)                                    =>
        replaced(Map(Source -> "STATIC_TOKEN", "bearer.auth.token" -> token))
      case SchemaRegistryAuth.OAuth(endpoint, client, secret, scope, cluster, pool) =>
        val optional = Seq(
          "bearer.auth.scope"            -> scope,
          "bearer.auth.logical.cluster"  -> cluster,
          "bearer.auth.identity.pool.id" -> pool,
        ).collect { case (key, Some(value)) => key -> value }

        replaced(
          Map(
            Source                      -> OAuthSource,
            Issuer                      -> endpoint,
            "bearer.auth.client.id"     -> client,
            "bearer.auth.client.secret" -> secret,
          ) ++ optional,
        )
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

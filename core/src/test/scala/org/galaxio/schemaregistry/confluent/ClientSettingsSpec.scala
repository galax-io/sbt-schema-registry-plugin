package org.galaxio.schemaregistry
package confluent

import org.scalatest.EitherValues
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.concurrent.duration.*

class ClientSettingsSpec extends AnyFlatSpec with Matchers with EitherValues {

  private val first  = "http://first:8081"
  private val second = "http://second:8081"

  private def read(
      urls: Seq[String] = Seq(first),
      auth: Option[SchemaRegistryAuth] = None,
      properties: Map[String, String] = Map.empty,
      timeout: FiniteDuration = 60.seconds,
  ): Either[String, ClientSettings] =
    ClientSettings.from(urls, auth, properties, timeout)

  "The client" should "be told not to retry, however the build asks for it" in {
    val configs =
      read(properties = Map("max.retries" -> "7", "schema.registry.max.retries" -> "5", "proxy.host" -> "p")).value.configs

    configs.get("max.retries") shouldBe Some("0")
    configs should not contain key("schema.registry.max.retries")
  }

  "A socket timeout" should "be the share of the deadline of each address, and the connect one at most 10 seconds" in {
    val timeouts = Seq(
      read(urls = Seq(first, second), timeout = 60.seconds),
      read(timeout = 4.seconds),
      read(urls = Seq(first, second, first), timeout = 2.millis),
    ).map(answer => answer.map(settings => (settings.connectTimeout, settings.readTimeout)).value)

    timeouts shouldBe Seq((10.seconds, 30.seconds), (4.seconds, 4.seconds), (1.milli, 1.milli))
  }

  it should "be the one of the build when that one is shorter" in {
    val settings =
      read(properties = Map("http.read.timeout.ms" -> "5000", "schema.registry.http.connect.timeout.ms" -> "1000")).value

    (settings.connectTimeout, settings.readTimeout) shouldBe ((1.second, 5.seconds))
    settings.configs shouldBe empty
  }

  it should "stay the share of the deadline when the one of the build is longer" in {
    val settings = read(properties = Map("http.read.timeout.ms" -> "600000"), timeout = 4.seconds).value

    settings.readTimeout shouldBe 4.seconds
  }

  it should "refuse one of the build that is not a positive number" in {
    Seq("0", "-1", "soon").foreach { bad =>
      read(properties = Map("http.read.timeout.ms" -> bad)).left.value should include("http.read.timeout.ms")
    }
  }

  "The host name of a certificate" should "be checked by a client that has settings" in {
    val configs = read(properties = Map("ssl.truststore.location" -> "store")).value.configs

    configs.get("schema.registry.ssl.endpoint.identification.algorithm") shouldBe Some("https")
  }

  it should "be checked as the build says, none and empty included, under the name the client reads it by" in {
    val algorithm = "ssl.endpoint.identification.algorithm"
    val chosen    = for {
      key   <- Seq(algorithm, s"schema.registry.$algorithm")
      value <- Seq("none", "", "https")
    } yield key -> value

    chosen.foreach { case (key, value) =>
      val configs = read(properties = Map(key -> value)).value.configs

      configs.filter { case (name, _) => name.endsWith(algorithm) } shouldBe Map(s"schema.registry.$algorithm" -> value)
    }
  }

  it should "be the one of the name with the prefix when the build gives both" in {
    val algorithm = "ssl.endpoint.identification.algorithm"
    val configs   = read(properties = Map(algorithm -> "none", s"schema.registry.$algorithm" -> "https")).value.configs

    configs.filter { case (name, _) => name.endsWith(algorithm) } shouldBe Map(s"schema.registry.$algorithm" -> "https")
  }

  it should "be left to the JVM when the build has no settings" in {
    read().value.configs shouldBe empty
  }

  private val oauth = new SchemaRegistryAuth.OAuth("https://idp.example/token", "build", "client-shh")

  private def bearer(settings: ClientSettings): Map[String, String] =
    settings.configs.filter { case (name, _) => name.contains("bearer.auth.") }

  "A bearer token" should "be sent as a static one, in place of the keys of the properties that say otherwise" in {
    val properties = Map(
      "schema.registry.bearer.auth.token" -> "other",
      "bearer.auth.credentials.source"    -> "OAUTHBEARER",
      "bearer.auth.logical.cluster"       -> "lsrc-9",
    )
    val settings   = read(auth = Some(SchemaRegistryAuth.BearerToken("jwt-value")), properties = properties).value

    bearer(settings) shouldBe Map(
      "bearer.auth.credentials.source" -> "STATIC_TOKEN",
      "bearer.auth.token"              -> "jwt-value",
      "bearer.auth.logical.cluster"    -> "lsrc-9",
    )
  }

  "OAuth" should "be sent as the client credentials for the token address, without what was not given" in {
    bearer(read(auth = Some(oauth)).value) shouldBe Map(
      "bearer.auth.credentials.source"  -> "OAUTHBEARER",
      "bearer.auth.issuer.endpoint.url" -> "https://idp.example/token",
      "bearer.auth.client.id"           -> "build",
      "bearer.auth.client.secret"       -> "client-shh",
    )
  }

  it should "be sent with the scope, the logical cluster and the identity pool when they are given" in {
    val all = oauth.copy(scope = Some("schema-registry"), logicalCluster = Some("lsrc-1"), identityPoolId = Some("pool-1"))

    bearer(read(auth = Some(all)).value) should contain allOf (
      "bearer.auth.scope"            -> "schema-registry",
      "bearer.auth.logical.cluster"  -> "lsrc-1",
      "bearer.auth.identity.pool.id" -> "pool-1",
    )
  }

  "A bearer authentication that cannot work" should "be refused, naming what is wrong and no secret" in {
    Seq(
      SchemaRegistryAuth.BearerToken("")                                          -> "bearer token",
      SchemaRegistryAuth.BearerToken("jwt value")                                 -> "bearer token",
      SchemaRegistryAuth.BearerToken("jwt-value\n")                               -> "bearer token",
      oauth.copy(clientId = "")                                                   -> "client id",
      oauth.copy(clientSecret = "")                                               -> "client secret",
      oauth.copy(tokenEndpoint = "ftp://idp.example/token")                       -> "token address",
      oauth.copy(tokenEndpoint = "idp.example/token")                             -> "token address",
      oauth.copy(tokenEndpoint = "https://idp.example/a,https://other.example/b") -> "token address",
      oauth.copy(logicalCluster = Some("lsrc\t1"))                                -> "logical cluster",
      oauth.copy(tokenEndpoint = "https://me:word@idp.example/token")             -> "token address",
      oauth.copy(tokenEndpoint = "https://@/token")                               -> "token address",
      oauth.copy(tokenEndpoint = "https://:8080/token")                           -> "token address",
    ).foreach { case (auth, named) =>
      val error = read(auth = Some(auth)).left.value

      error should include(named)
      (error should not).include("jwt")
      (error should not).include("client-shh")
      (error should not).include("word@")
    }
  }

  private def written(address: String): Map[String, String] =
    Map("bearer.auth.credentials.source" -> "OAUTHBEARER", "bearer.auth.issuer.endpoint.url" -> address)

  "A token address written in the properties" should "be refused when it has a login, without showing it" in {
    val error = read(properties = written("https://me:word@idp.example/token")).left.value

    error should include("has an @")
    (error should not).include("word")
  }

  it should "be refused when either of its two keys has a login" in {
    val both = written("https://me:word@idp.example/token") +
      ("schema.registry.bearer.auth.issuer.endpoint.url" -> "https://idp.example/token")

    val error = read(properties = both).left.value

    error should include("has an @")
    (error should not).include("word")
  }

  it should "be refused with an @ anywhere, whatever was not percent-encoded around it" in {
    Seq(
      "https://me:/hunter2@idp.example/token",
      "https://me:123456/hunter2@idp.example/token",
      "https://me:123/hunter2@idp.example/token",
      "https://corp/alice:hunter2@idp.example/token",
      "https://me:wo/rd@idp.example/token",
      "https://me:wo?rd@idp.example/token",
      "https://[me:hunter2@idp.example]/token",
      "https://:123/hunter2@idp.example/token",
      "https://idp.example/tenants/@default/token",
    ).foreach { address =>
      Seq(read(properties = written(address)), read(auth = Some(oauth.copy(tokenEndpoint = address)))).foreach { refused =>
        val error = refused.left.value

        error should include("%40")
        (error should not).include("hunter2")
      }
    }
  }

  it should "be taken with an @ that is percent-encoded" in {
    val address = "https://idp.example/tenants/%40default/token"

    read(properties = written(address)).value.tokenAddress shouldBe Some(address)
    read(auth = Some(oauth.copy(tokenEndpoint = address))).value.tokenAddress shouldBe Some(address)
  }

  it should "be refused unless it is one http or https address" in {
    Seq("file:///etc/passwd", "*", "", "https://a.example/token,https://b.example/token", " https://idp.example/token")
      .foreach(address => read(properties = written(address)).left.value should include("token address"))
  }

  private val mistyped = Seq(
    "https://me:hunter2/token",
    "https://me:hunter2%40idp.example/token",
    "https://me%3Ahunter2%40idp.example/token",
    "https://[me:hunter2]/token",
  )

  it should "be refused when a login stands where the server and its port belong, without showing it" in {
    mistyped.foreach { address =>
      Seq(read(properties = written(address)), read(auth = Some(oauth.copy(tokenEndpoint = address)))).foreach { refused =>
        val error = refused.left.value

        error should include("token address")
        (error should not).include("hunter2")
      }
    }
  }

  it should "be taken with a server, a port and an IPv6 address" in {
    Seq("http://my_idp:8080/token", "https://[2001:db8::1]:443/token", "HTTPS://idp.example")
      .foreach(address => read(properties = written(address)).value.tokenAddress shouldBe Some(address))
  }

  it should "be starred in what is shown unless it reads as an address" in {
    mistyped.foreach { address =>
      ClientSettings.shown(written(address)).values.mkString should not include "hunter2"
      oauth.copy(tokenEndpoint = address).toString should not include "hunter2"
    }
  }

  it should "be starred whole when what follows its login does not read as an address" in {
    Seq(
      "https://me:p@ssword%40idp.example/token",
      "https://me@corp.example%3Ahunter2%40idp.example/token",
      "my@hunter2",
    ).foreach { address =>
      ClientSettings.shown(written(address)).values.toSeq should contain("***")
      oauth.copy(tokenEndpoint = address).toString should startWith("OAuth(***,build,***")
    }
  }

  it should "not be read when the authentication of the build takes its place" in {
    Seq("", "file:///tmp/token", "https://me:hunter2@idp.example/token").foreach { address =>
      read(auth = Some(oauth), properties = written(address)).value.tokenAddress shouldBe Some(oauth.tokenEndpoint)
    }
  }

  "Properties shown in a log" should "hide the login of an address in them" in {
    ClientSettings.shown(written("https://me:word@idp.example/token")).values.mkString should
      (include("***@idp.example/token") and not include "word")
  }

  it should "be refused beside a login in an address" in {
    Seq(SchemaRegistryAuth.BearerToken("jwt-value"), oauth).foreach { auth =>
      val error = read(urls = Seq("http://a:pass-word@first:8081"), auth = Some(auth)).left.value

      error should include("login")
      (error should not).include("pass-word")
    }
  }

  "A token or a client secret of the authentication" should "be starred in a message" in {
    read(auth = Some(SchemaRegistryAuth.BearerToken("jwt-value"))).value.redact("sent jwt-value") shouldBe "sent ***"
    read(auth = Some(oauth)).value.redact("sent client-shh") shouldBe "sent ***"
  }

  "The token address" should "be that of OAuth, typed or written in the properties, and none otherwise" in {
    val written = Map(
      "schema.registry.bearer.auth.credentials.source"  -> "OAUTHBEARER",
      "schema.registry.bearer.auth.issuer.endpoint.url" -> "https://written.example/token",
    )

    read(auth = Some(oauth)).value.tokenAddress shouldBe Some("https://idp.example/token")
    read(properties = written).value.tokenAddress shouldBe Some("https://written.example/token")
    read(auth = Some(SchemaRegistryAuth.BearerToken("jwt-value")), properties = written).value.tokenAddress shouldBe None
    read().value.tokenAddress shouldBe None
  }

  private def userInfo(settings: ClientSettings): Map[String, String] =
    settings.configs.filter { case (name, _) => name.contains("basic.auth.") }

  private def sent(info: String): Map[String, String] =
    Map("basic.auth.credentials.source" -> "USER_INFO", "basic.auth.user.info" -> info)

  "A login in an address" should "be taken out of it and, decoded, sent to every address" in {
    val settings = read(urls = Seq("http://al%40ice:p%3Ass+w@first:8081/path", second)).value

    settings.urls shouldBe Seq("http://first:8081/path", second)
    userInfo(settings) shouldBe sent("al@ice:p:ss+w")
  }

  it should "be taken out of it and not sent when the build names its own authentication" in {
    val settings = read(
      urls = Seq("http://url:url-password@first:8081"),
      auth = Some(SchemaRegistryAuth.BasicAuth("key", "key-password")),
      properties = Map(
        "schema.registry.basic.auth.user.info"          -> "other:other-password",
        "schema.registry.basic.auth.credentials.source" -> "URL",
        "basic.auth.user.info"                          -> "third:third-password",
      ),
    ).value

    settings.urls shouldBe Seq(first)
    userInfo(settings) shouldBe sent("key:key-password")
  }

  it should "be refused when another address has another one" in {
    val error = read(urls = Seq("http://a:one@first:8081", "http://a:two@second:8081")).left.value

    error should include("different logins")
    (error should not).include("one")
    (error should not).include("two")
  }

  it should "be refused beside a bearer authentication" in {
    Seq("bearer.auth.credentials.source", "schema.registry.bearer.auth.token").foreach { key =>
      val error = read(urls = Seq("http://a:pass-word@first:8081"), properties = Map(key -> "STATIC_TOKEN")).left.value

      error should include("bearer")
      (error should not).include("pass-word")
    }
  }

  it should "be refused, not repeated, when it was not percent-encoded" in {
    val error = read(urls = Seq("http://a:pa/ss@first:8081")).left.value

    error should include("percent-encode")
    (error should not).include("pa/ss")
  }

  "An address" should "be taken without the spaces around it" in {
    val settings = read(urls = Seq(" http://a:pass-word@first:8081 ", s"$second\t")).value

    settings.urls shouldBe Seq(first, second)
    userInfo(settings) shouldBe sent("a:pass-word")
  }

  it should "be refused, not repeated, when a password was not percent-encoded and still reads as a port and a path" in {
    Seq("http://a:/pass-word@first:8081", "http://a:12/pass-word@first:8081").foreach { url =>
      val error = read(urls = Seq(url)).left.value

      error should include("percent-encode")
      (error should not).include("pass-word")
    }
  }

  "A secret" should "be starred in a message, a password from an address both as written and decoded" in {
    val settings = read(urls = Seq("http://alice:url%20word@first:8081")).value

    settings.redact("sent url%20word and url word") shouldBe "sent *** and ***"
  }

  it should "be starred when it is a password of the authentication or the value of a property that holds one" in {
    val properties = Map(
      "ssl.keystore.password"            -> "store-word",
      "schema.registry.ssl.keystore.key" -> "KEY-BYTES",
      "ssl.private.key"                  -> "PEM-BYTES",
      "bearer.auth.client.secret"        -> "client-shh",
      "bearer.auth.token"                -> "jwt-value",
      "sasl.jaas.config"                 -> "module-line",
      "proxy.host"                       -> "proxy-name",
    )
    val settings   = read(auth = Some(SchemaRegistryAuth.BasicAuth("key", "auth-word")), properties = properties).value

    settings
      .redact((properties - "proxy.host").values.mkString(" ")) shouldBe Seq.fill(properties.size - 1)("***").mkString(" ")
    settings.redact("auth-word through proxy-name as key") shouldBe "*** through proxy-name as key"
  }

  it should "be starred with and without the user it is written with" in {
    val settings = read(properties = Map("schema.registry.basic.auth.user.info" -> "bob:bob-word")).value

    settings.redact("bob:bob-word, then bob-word alone") shouldBe "***, then *** alone"
  }

  it should "be starred whole when a shorter one is a part of it, and an empty one changes nothing" in {
    val properties =
      Map("ssl.key.password" -> "word", "ssl.keystore.password" -> "word-and-more", "ssl.truststore.password" -> "")

    read(properties = properties).value.redact("word-and-more, word") shouldBe "***, ***"
  }

  "A context in the address" should "be taken off the names the registry answers with" in {
    val written = Seq(
      "http://registry:8081/contexts/.dev",
      "http://registry:8081/contexts/dev/",
      "http://registry:8081/contexts/:.dev:",
      "http://registry:8081/contexts/%3A.dev%3A",
      "https://gateway/registry/contexts/.dev",
    )

    written.map(url => ClientSettings.from(Seq(url), None, Map.empty, 30.seconds).map(_.unqualified(":.dev:orders"))) shouldBe
      written.map(_ => Right("orders"))
  }

  it should "leave the names alone when the address names none or the default one" in {
    val written = Seq("http://registry:8081", "http://registry:8081/contexts/:.:", "http://contexts/dev")

    written.map(url => ClientSettings.from(Seq(url), None, Map.empty, 30.seconds).map(_.unqualified(":.dev:orders"))) shouldBe
      written.map(_ => Right(":.dev:orders"))
  }

  it should "be one for all the addresses of a build" in {
    ClientSettings.from(Seq("http://one/contexts/.dev", "http://two/contexts/dev"), None, Map.empty, 30.seconds) shouldBe
      a[Right[?, ?]]
    ClientSettings.from(Seq("http://one/contexts/.dev", "http://two"), None, Map.empty, 30.seconds) shouldBe
      Left("the addresses of schemaRegistryUrls name different contexts")
  }
}

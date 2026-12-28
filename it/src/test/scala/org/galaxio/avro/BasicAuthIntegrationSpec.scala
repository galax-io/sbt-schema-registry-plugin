package org.galaxio.avro

import com.sun.net.httpserver.{HttpExchange, HttpHandler, HttpServer}
import io.confluent.kafka.schemaregistry.avro.AvroSchema
import io.confluent.kafka.schemaregistry.client.CachedSchemaRegistryClient
import io.confluent.kafka.schemaregistry.client.rest.exceptions.RestClientException
import org.apache.avro.Schema
import org.scalatest.BeforeAndAfterAll
import org.scalatest.EitherValues._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.containers.{GenericContainer => JGenericContainer, Network}
import org.testcontainers.images.builder.Transferable
import org.testcontainers.kafka.ConfluentKafkaContainer
import org.testcontainers.utility.DockerImageName
import sbt.util.Logger

import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.{Base64, Collections, HashMap => JHashMap}
import scala.jdk.CollectionConverters._
import scala.util.Try

/** End-to-end HTTP Basic Auth integration tests exercising the real `CachedSchemaRegistryClient` boundary built by
  * `Downloader`.
  */
class BasicAuthIntegrationSpec extends AnyFlatSpec with Matchers with BeforeAndAfterAll {

  private val kafkaImage          = "confluentinc/cp-kafka:7.5.0"
  private val schemaRegistryImage = "confluentinc/cp-schema-registry:7.5.0"
  private val validUser           = "sr-user"
  private val validPassword       = "s3cr3t p@ss"
  private val seededSubject       = "it-basic-auth-protected"
  private val seededSchemaJson    =
    """{"type":"record","name":"ItBasicAuthProtected","namespace":"org.galaxio","fields":[{"name":"id","type":"long"}]}"""
  private val silentLogger        = Logger.Null

  @volatile private var network: Network                        = null.asInstanceOf[Network]
  @volatile private var kafka: ConfluentKafkaContainer          = null.asInstanceOf[ConfluentKafkaContainer]
  @volatile private var sr: JGenericContainer[_]                = null.asInstanceOf[JGenericContainer[_]]
  @volatile private var adminClient: CachedSchemaRegistryClient = null.asInstanceOf[CachedSchemaRegistryClient]
  private var registryUrl: String                               = null.asInstanceOf[String]

  override def beforeAll(): Unit = {
    super.beforeAll()
    try {
      network = Network.newNetwork()

      kafka = new ConfluentKafkaContainer(DockerImageName.parse(kafkaImage))
      kafka.withListener("kafka:19092")
      kafka.withNetwork(network)
      kafka.start()

      val jaasConf     =
        """SchemaRegistry-Props {
          |  org.eclipse.jetty.jaas.spi.PropertyFileLoginModule required
          |  file="/etc/schema-registry/password-file";
          |};
          |""".stripMargin
      val passwordFile = s"$validUser: $validPassword,admin\n"

      sr = new JGenericContainer(DockerImageName.parse(schemaRegistryImage))
      sr.withNetwork(network)
      sr.withExposedPorts(8081)
      sr.withEnv("SCHEMA_REGISTRY_HOST_NAME", "schema-registry")
      sr.withEnv("SCHEMA_REGISTRY_KAFKASTORE_BOOTSTRAP_SERVERS", "PLAINTEXT://kafka:19092")
      sr.withEnv("SCHEMA_REGISTRY_KAFKASTORE_TIMEOUT_MS", "10000")
      sr.withEnv("SCHEMA_REGISTRY_AUTHENTICATION_METHOD", "BASIC")
      sr.withEnv("SCHEMA_REGISTRY_AUTHENTICATION_REALM", "SchemaRegistry-Props")
      sr.withEnv("SCHEMA_REGISTRY_AUTHENTICATION_ROLES", "admin")
      sr.withEnv("SCHEMA_REGISTRY_OPTS", "-Djava.security.auth.login.config=/etc/schema-registry/jaas.conf")
      sr.withCopyToContainer(Transferable.of(jaasConf), "/etc/schema-registry/jaas.conf")
      sr.withCopyToContainer(Transferable.of(passwordFile), "/etc/schema-registry/password-file")
      sr.waitingFor(Wait.forHttp("/subjects").forStatusCode(401))
      sr.start()

      registryUrl = s"http://${sr.getHost}:${sr.getMappedPort(8081)}"
      val clientConfig = new JHashMap[String, Any]()
      clientConfig.put("basic.auth.credentials.source", "USER_INFO")
      clientConfig.put("basic.auth.user.info", s"$validUser:$validPassword")
      adminClient = new CachedSchemaRegistryClient(Collections.singletonList(registryUrl), 100, clientConfig)
      adminClient.register(seededSubject, new AvroSchema(new Schema.Parser().parse(seededSchemaJson)))
      ()
    } catch {
      case e: Throwable =>
        stopQuietly()
        throw e
    }
  }

  override def afterAll(): Unit =
    try stopQuietly()
    finally super.afterAll()

  private def stopQuietly(): Unit = {
    Option(adminClient).foreach(c => Try(c.close()))
    Option(sr).foreach(c => Try(c.stop()))
    Option(kafka).foreach(c => Try(c.stop()))
    Option(network).foreach(c => Try(c.close()))
  }

  private def withTempDir(test: Path => Any): Unit = {
    val dir = Files.createTempDirectory("basic-auth-it")
    try test(dir)
    finally Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(Files.deleteIfExists(_))
  }

  private def withDownloader(downloader: Downloader)(test: Downloader => Any): Unit =
    try test(downloader)
    finally downloader.close()

  private def readFile(path: Path): String =
    new String(Files.readAllBytes(path), StandardCharsets.UTF_8)

  @annotation.tailrec
  private def findRestClientException(t: Throwable): Option[RestClientException] = t match {
    case null                   => None
    case r: RestClientException => Some(r)
    case other                  =>
      val next = other.getCause
      if (next == null || (next eq other)) None else findRestClientException(next)
  }

  private def assertUnauthorized(result: Either[DownloadError, Path]): Unit = {
    result shouldBe a[Left[_, _]]
    val fetchError = result.left.value.asInstanceOf[DownloadError.SchemaFetchFailed]
    val restEx     = findRestClientException(fetchError.error)
      .getOrElse(fail(s"Expected RestClientException cause, got: ${fetchError.error}"))
    restEx.getStatus shouldBe 401
  }

  private def basicHeader(user: String, password: String): String =
    "Basic " + Base64.getEncoder.encodeToString(s"$user:$password".getBytes(StandardCharsets.UTF_8))

  private def withWireAuthServer(
      expectedUser: String,
      expectedPassword: String,
      subject: String,
      schemaJson: String,
  )(test: (String, ConcurrentLinkedQueue[String]) => Any): Unit = {
    val expectedHeader  = basicHeader(expectedUser, expectedPassword)
    val observedHeaders = new ConcurrentLinkedQueue[String]()
    val server          = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
    val escapedSchema   = schemaJson.replace("\\", "\\\\").replace("\"", "\\\"")
    val responseJson    = s"""{"subject":"$subject","version":1,"id":1,"schemaType":"AVRO","schema":"$escapedSchema"}"""

    server.createContext(
      "/",
      new HttpHandler {
        override def handle(exchange: HttpExchange): Unit = {
          val reqBody = exchange.getRequestBody
          try while (reqBody.read() != -1) {}
          finally reqBody.close()

          val authHeader = exchange.getRequestHeaders.getFirst("Authorization")
          Option(authHeader).foreach(observedHeaders.add)

          if (authHeader != expectedHeader) {
            val bytes = """{"error_code":401,"message":"Unauthorized"}""".getBytes(StandardCharsets.UTF_8)
            exchange.getResponseHeaders.add("WWW-Authenticate", """Basic realm="SchemaRegistry"""")
            exchange.getResponseHeaders.add("Content-Type", "application/vnd.schemaregistry.v1+json")
            exchange.sendResponseHeaders(401, bytes.length.toLong)
            val out   = exchange.getResponseBody
            try out.write(bytes)
            finally out.close()
          } else if (exchange.getRequestURI.getPath == s"/subjects/$subject/versions/1") {
            val bytes = responseJson.getBytes(StandardCharsets.UTF_8)
            exchange.getResponseHeaders.add("Content-Type", "application/vnd.schemaregistry.v1+json")
            exchange.sendResponseHeaders(200, bytes.length.toLong)
            val out   = exchange.getResponseBody
            try out.write(bytes)
            finally out.close()
          } else {
            val bytes = """{"error_code":40401,"message":"Subject not found"}""".getBytes(StandardCharsets.UTF_8)
            exchange.getResponseHeaders.add("Content-Type", "application/vnd.schemaregistry.v1+json")
            exchange.sendResponseHeaders(404, bytes.length.toLong)
            val out   = exchange.getResponseBody
            try out.write(bytes)
            finally out.close()
          }
        }
      },
    )
    server.start()
    try test(s"http://127.0.0.1:${server.getAddress.getPort}", observedHeaders)
    finally server.stop(0)
  }

  "Downloader with BasicAuth (Testcontainers Schema Registry)" should "download protected schema when valid BasicAuth credentials with whitespace and punctuation are provided" in withTempDir {
    dir =>
      withDownloader(
        Downloader(
          registryUrl,
          dir,
          silentLogger,
          auth = Some(SchemaRegistryAuth.BasicAuth(validUser, validPassword)),
        ),
      ) { downloader =>
        val result = downloader.schemaSubjectToFile(RegistrySubject(seededSubject, 1))
        result shouldBe a[Right[_, _]]
        val file   = dir.resolve(s"$seededSubject-1.avsc")
        Files.exists(file) shouldBe true
        readFile(file) shouldBe seededSchemaJson
      }
  }

  it should "reject downloads with HTTP 401 when BasicAuth is None, wrong, or masked with ***" in withTempDir { dir =>
    val rejectedAuths: Seq[(String, Option[SchemaRegistryAuth])] = Seq(
      "none"   -> None,
      "wrong"  -> Some(SchemaRegistryAuth.BasicAuth(validUser, "wrong")),
      "masked" -> Some(SchemaRegistryAuth.BasicAuth(validUser, "***")),
    )

    rejectedAuths.foreach { case (label, authOpt) =>
      val subDir = Files.createDirectories(dir.resolve(label))
      withDownloader(Downloader(registryUrl, subDir, silentLogger, auth = authOpt)) { downloader =>
        val result = downloader.schemaSubjectToFile(RegistrySubject(seededSubject, 1))
        assertUnauthorized(result)
      }
    }
  }

  "A list of addresses with BasicAuth" should "work in every task when the first address does not answer" in withTempDir { dir =>
    val auth      = Some(SchemaRegistryAuth.BasicAuth(validUser, validPassword))
    val addresses = s"http://127.0.0.1:1,$registryUrl"
    val cfg       = DownloadConfig(
      subjects = Seq(RegistrySubject(seededSubject, 1)),
      patterns = Nil,
      incremental = true,
      parallelism = 4,
      retries = 0,
      resolveReferences = true,
      targetFolder = dir.resolve("avro"),
      manifestFile = dir.resolve(".schema-versions.json"),
    )
    DownloadOrchestrator.runForBuild(addresses, 100, auth, Map.empty, cfg, silentLogger) shouldBe
      Right(DownloadSummary(1, 0, Nil))

    val file   = Files.write(dir.resolve("Protected.avsc"), seededSchemaJson.getBytes(StandardCharsets.UTF_8)).toFile
    val client = Downloader.buildClient(addresses, auth = auth)
    try {
      Registrar.registerAll(client, List(RegistryRegistration("it-basic-auth-list", file))).head.isRight shouldBe true
      CompatibilityChecker.checkOne(client, RegistryRegistration(seededSubject, file)) shouldBe
        CompatibilityResult.Compatible(seededSubject)
      SubjectExplorer.listAll(client, Some(seededSubject)).map(_.size) shouldBe Right(1)
    } finally client.close()
  }

  "Downloader with BasicAuth (HTTP wire check)" should "send exact Authorization header for an empty password and reject missing, wrong, or masked credentials" in withTempDir {
    dir =>
      val subject    = "wire-empty-pw"
      val schemaJson = """{"type":"record","name":"WireEmpty","fields":[{"name":"id","type":"long"}]}"""

      withWireAuthServer(validUser, "", subject, schemaJson) { (wireUrl, observedHeaders) =>
        val okDir = Files.createDirectories(dir.resolve("ok"))
        withDownloader(
          Downloader(wireUrl, okDir, silentLogger, auth = Some(SchemaRegistryAuth.BasicAuth(validUser, ""))),
        ) { downloader =>
          val result = downloader.schemaSubjectToFile(RegistrySubject(subject, 1))
          result shouldBe a[Right[_, _]]
          val file   = okDir.resolve(s"$subject-1.avsc")
          Files.exists(file) shouldBe true
          readFile(file) shouldBe schemaJson
        }

        val headers = observedHeaders.asScala.toList
        headers should contain(basicHeader(validUser, ""))

        Seq(
          "none"   -> None,
          "wrong"  -> Some(SchemaRegistryAuth.BasicAuth(validUser, "wrong")),
          "masked" -> Some(SchemaRegistryAuth.BasicAuth(validUser, "***")),
        ).foreach { case (label, authOpt) =>
          val failDir = Files.createDirectories(dir.resolve(label))
          withDownloader(Downloader(wireUrl, failDir, silentLogger, auth = authOpt)) { downloader =>
            assertUnauthorized(downloader.schemaSubjectToFile(RegistrySubject(subject, 1)))
          }
        }
      }
  }

  it should "send exact Authorization header for whitespace and punctuation password and reject missing, wrong, or masked credentials" in withTempDir {
    dir =>
      val subject    = "wire-space-pw"
      val schemaJson = """{"type":"record","name":"WireSpace","fields":[{"name":"id","type":"long"}]}"""

      withWireAuthServer(validUser, validPassword, subject, schemaJson) { (wireUrl, observedHeaders) =>
        val okDir = Files.createDirectories(dir.resolve("ok"))
        withDownloader(
          Downloader(wireUrl, okDir, silentLogger, auth = Some(SchemaRegistryAuth.BasicAuth(validUser, validPassword))),
        ) { downloader =>
          val result = downloader.schemaSubjectToFile(RegistrySubject(subject, 1))
          result shouldBe a[Right[_, _]]
          val file   = okDir.resolve(s"$subject-1.avsc")
          Files.exists(file) shouldBe true
          readFile(file) shouldBe schemaJson
        }

        val headers = observedHeaders.asScala.toList
        headers should contain(basicHeader(validUser, validPassword))

        Seq(
          "none"   -> None,
          "wrong"  -> Some(SchemaRegistryAuth.BasicAuth(validUser, "wrong")),
          "masked" -> Some(SchemaRegistryAuth.BasicAuth(validUser, "***")),
        ).foreach { case (label, authOpt) =>
          val failDir = Files.createDirectories(dir.resolve(label))
          withDownloader(Downloader(wireUrl, failDir, silentLogger, auth = authOpt)) { downloader =>
            assertUnauthorized(downloader.schemaSubjectToFile(RegistrySubject(subject, 1)))
          }
        }
      }
  }
}

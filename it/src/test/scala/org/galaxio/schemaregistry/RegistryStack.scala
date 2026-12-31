package org.galaxio.schemaregistry

import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.containers.{GenericContainer, Network}
import org.testcontainers.kafka.ConfluentKafkaContainer

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}

/** One Kafka and one Schema Registry for the JVM of the tests; Testcontainers removes them when it exits. */
object RegistryStack {

  private val version = sys.props("confluent.version")

  private final class Container(image: String) extends GenericContainer[Container](s"confluentinc/cp-schema-registry:$image")

  private lazy val network = Network.newNetwork()

  private lazy val kafka = {
    val broker = ConfluentKafkaContainer(s"confluentinc/cp-kafka:$version")
      .withListener("kafka:19092")
      .withNetwork(network)
    broker.start()
    broker
  }

  lazy val url: String = started(version, "schema-registry", "_schemas")

  /** A registry from before 8, which answers a write with no version. It keeps its schemas apart from the other one's. */
  lazy val older: String = started("7.9.5", "schema-registry-older", "_schemas_older")

  private def started(image: String, name: String, topic: String): String = {
    val broker   = kafka
    val registry = Container(image)
      .withNetwork(broker.getNetwork)
      .withExposedPorts(8081)
      .withEnv("SCHEMA_REGISTRY_HOST_NAME", name)
      .withEnv("SCHEMA_REGISTRY_KAFKASTORE_BOOTSTRAP_SERVERS", "PLAINTEXT://kafka:19092")
      .withEnv("SCHEMA_REGISTRY_KAFKASTORE_TOPIC", topic)
      .withEnv("SCHEMA_REGISTRY_SCHEMA_REGISTRY_GROUP_ID", name)
      .withEnv("SCHEMA_REGISTRY_LISTENERS", "http://0.0.0.0:8081")
      .waitingFor(Wait.forHttp("/subjects").forPort(8081))
    registry.start()

    s"http://${registry.getHost}:${registry.getMappedPort(8081)}"
  }

  /** Registers a version of a subject and fails when the registry refuses it. */
  def register(subject: String, schemaType: String, schema: String, references: (String, String, Int)*): Unit = {
    val referred = references
      .map((name, of, version) => s"""{"name":${quoted(name)},"subject":${quoted(of)},"version":$version}""")
      .mkString("[", ",", "]")
    val request  = HttpRequest
      .newBuilder(URI.create(s"$url/subjects/$subject/versions"))
      .header("Content-Type", "application/vnd.schemaregistry.v1+json")
      .POST(HttpRequest.BodyPublishers.ofString(s"""{"schemaType":"$schemaType","schema":${quoted(
          schema,
        )},"references":$referred}"""))
      .build()
    val response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())
    require(response.statusCode == 200, s"registering $subject failed: ${response.statusCode} ${response.body}")
  }

  private def quoted(text: String): String =
    text.flatMap {
      case '"'  => "\\\""
      case '\\' => "\\\\"
      case '\n' => "\\n"
      case char => char.toString
    }.mkString("\"", "", "\"")
}

import sbt.*

object Dependencies {
  private object Versions {
    val schReqClient   = "8.4.1"
    val scalatest      = "3.2.20"
    val mockito        = "2.2.5"
    val testcontainers = "1.21.4"
  }

  /** The version of the Confluent platform: the client of the plugin and the images of the test registry. */
  val confluentVersion: String = Versions.schReqClient

  lazy val schemaRegistryClient: ModuleID = "io.confluent" % "kafka-schema-registry-client" % confluentVersion

  /** The parsers of Protobuf and JSON Schema. A build that validates them adds them itself; here only the tests do. */
  lazy val protobufProvider: ModuleID   = "io.confluent" % "kafka-protobuf-provider"    % confluentVersion
  lazy val jsonSchemaProvider: ModuleID = "io.confluent" % "kafka-json-schema-provider" % confluentVersion

  lazy val scalatest: ModuleID    = "org.scalatest" %% "scalatest"               % Versions.scalatest
  lazy val mockitoScala: ModuleID = "org.mockito"   %% "mockito-scala-scalatest" % Versions.mockito

  lazy val testcontainersKafka: ModuleID = "org.testcontainers" % "kafka" % Versions.testcontainers
}

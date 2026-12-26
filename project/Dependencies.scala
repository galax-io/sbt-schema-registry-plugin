import sbt.*

object Dependencies {
  private object Versions {
    val schReqClient     = "8.4.1"
    val scalatest        = "3.2.20"
    val mockito          = "2.2.5"
    val testcontainers   = "1.21.4"
    val collectionCompat = "2.14.0"
    val guava            = "33.7.2-jre"
    val lz4              = "1.11.4"
    val snappy           = "1.1.10.9"
  }

  lazy val schemaRegistryClient: ModuleID = "io.confluent" % "kafka-schema-registry-client" % Versions.schReqClient

  /** Libraries that kafka-schema-registry-client brings in at versions with known vulnerabilities, declared here at the fixed
    * ones.
    *
    * They are dependencies rather than `dependencyOverrides` because an override is not written to the published POM, so it
    * would fix this build and leave consumers on the vulnerable versions. Drop an entry once the client asks for a fixed
    * version itself.
    */
  lazy val patchedTransitives: Seq[ModuleID] = Seq(
    "com.google.guava"  % "guava"       % Versions.guava  % Runtime,
    "at.yawk.lz4"       % "lz4-java"    % Versions.lz4    % Runtime,
    "org.xerial.snappy" % "snappy-java" % Versions.snappy % Runtime,
  )

  // Backports `scala.jdk.CollectionConverters` to Scala 2.12 (no-op on Scala 3, which has it in stdlib),
  // so a single cross-compatible import compiles on both the sbt-1 (2.12) and sbt-2 (3) axes.
  lazy val collectionCompat: ModuleID =
    "org.scala-lang.modules" %% "scala-collection-compat" % Versions.collectionCompat

  lazy val scalatest: ModuleID    = "org.scalatest" %% "scalatest"               % Versions.scalatest
  lazy val mockitoScala: ModuleID = "org.mockito"   %% "mockito-scala-scalatest" % Versions.mockito

  lazy val testcontainersKafka: ModuleID = "org.testcontainers" % "kafka" % Versions.testcontainers

  lazy val protobufProvider: ModuleID   = "io.confluent" % "kafka-protobuf-provider"    % Versions.schReqClient
  lazy val jsonSchemaProvider: ModuleID = "io.confluent" % "kafka-json-schema-provider" % Versions.schReqClient
}

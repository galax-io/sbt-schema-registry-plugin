addSbtPlugin("org.galaxio" % "sbt-schema-registry-plugin" % sys.props("plugin.version"))
resolvers += "Confluent" at "https://packages.confluent.io/maven/"
Compile / unmanagedSourceDirectories += file(sys.props("scripted.fixtures"))
libraryDependencies ++= Seq(
  "io.confluent" % "kafka-protobuf-provider"    % sys.props("confluent.version"),
  "io.confluent" % "kafka-json-schema-provider" % sys.props("confluent.version"),
)

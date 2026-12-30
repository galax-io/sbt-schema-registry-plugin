addSbtPlugin("org.galaxio" % "sbt-schema-registry-plugin" % sys.props("plugin.version"))
resolvers += "Confluent" at "https://packages.confluent.io/maven/"
Compile / unmanagedSourceDirectories += file(sys.props("scripted.fixtures"))
addSbtPlugin("com.github.sbt" % "sbt-avro" % "4.1.0")
addSbtPlugin("com.julianpeeters" % "sbt-avrohugger" % "2.19.0")
addSbtPlugin("com.thesamet" % "sbt-protoc" % "1.1.0")

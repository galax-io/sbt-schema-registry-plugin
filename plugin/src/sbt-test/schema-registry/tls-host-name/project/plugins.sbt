addSbtPlugin("org.galaxio" % "sbt-schema-registry-plugin" % sys.props("plugin.version"))
resolvers += "Confluent" at "https://packages.confluent.io/maven/"
Compile / unmanagedSourceDirectories += file(sys.props("scripted.fixtures"))

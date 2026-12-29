addSbtPlugin("org.galaxio" % "sbt-schema-registry-plugin" % sys.props("plugin.version"))
addSbtPlugin("com.julianpeeters" % "sbt-avrohugger" % "2.19.0")
resolvers += "Confluent" at "https://packages.confluent.io/maven/"
Compile / unmanagedSourceDirectories += file(sys.props("scripted.fixtures"))

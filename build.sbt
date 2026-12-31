import Dependencies.*

/** The Scala version the targeted sbt 2.x ships. Bumped by hand together with `sbt2`: scala-steward does not track plain vals.
  */
val scala3 = "3.8.4"

/** The minimum sbt version the plugin supports. Bumped by hand. */
val sbt2 = "2.0.0"

lazy val commonSettings = Seq(
  scalaVersion      := scala3,
  semanticdbEnabled := true,
  scalacOptions     := Seq(
    "-encoding",
    "UTF-8",
    "-deprecation",
    "-feature",
    "-unchecked",
    "-Werror",
    "-Wunused:all",
    "-release:17",
  ),
  resolvers += "Confluent" at "https://packages.confluent.io/maven/",
)

/** The root aggregates only the plugin, so `publish` and `testFull` cover what is released and need no Docker. */
lazy val root = (project in file("."))
  .aggregate(sbtSchemaRegistryPlugin)
  .settings(commonSettings)
  .settings(
    name           := "sbt-schema-registry-plugin-root",
    publish / skip := true,
  )

/** The logic of the plugin, free of sbt. It is not published: its classes and sources go into the plugin's jars. */
lazy val core = (project in file("core"))
  .settings(commonSettings)
  .settings(
    name           := "sbt-schema-registry-plugin-core",
    publish / skip := true,
    libraryDependencies ++=
      Seq(schemaRegistryClient, scalatest % Test, mockitoScala % Test, protobufProvider % Test, jsonSchemaProvider % Test),
  )

lazy val sbtSchemaRegistryPlugin = (project in file("plugin"))
  .enablePlugins(SbtPlugin)
  .dependsOn(core % "compile-internal->compile; test-internal->compile")
  .aggregate(core)
  .settings(commonSettings)
  .settings(
    name                          := "sbt-schema-registry-plugin",
    pluginCrossBuild / sbtVersion := sbt2,
    libraryDependencies ++= Seq(schemaRegistryClient, scalatest % Test),
    libraryDependencies           := libraryDependencies.value.map { m =>
      if (m.organization == scalaOrganization.value && m.name == "scala3-library" && m.configurations.isEmpty) m % Provided
      else m
    },
    Compile / packageBin / mappings ++= (core / Compile / packageBin / mappings).value,
    Compile / packageSrc / mappings ++= (core / Compile / packageSrc / mappings).value,
    Compile / doc / tastyFiles ++= (core / Compile / tastyFiles).value,
    scriptedLaunchOpts ++= Seq(
      "-Xmx1024M",
      "-Dplugin.version=" + version.value,
      "-Dconfluent.version=" + confluentVersion,
      "-Dscripted.fixtures=" + (baseDirectory.value / "src" / "scripted-fixtures").getAbsolutePath,
    ),
    scriptedBufferLog             := false,
    mimaPreviousArtifacts         := Set.empty,
  )

lazy val it = (project in file("it"))
  .dependsOn(core)
  .settings(commonSettings)
  .settings(
    name           := "sbt-schema-registry-plugin-it",
    publish / skip := true,
    Test / fork    := true,
    Test / javaOptions += s"-Dconfluent.version=$confluentVersion",
    libraryDependencies ++= Seq(scalatest % Test, testcontainersKafka % Test),
  )

lazy val benchmarks = (project in file("benchmarks"))
  .enablePlugins(JmhPlugin)
  .dependsOn(core)
  .settings(commonSettings)
  .settings(
    name           := "sbt-schema-registry-plugin-benchmarks",
    publish / skip := true,
  )

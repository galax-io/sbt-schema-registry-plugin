val both  = taskKey[Unit]("checks that each list was registered by its own command")
val alone = taskKey[Unit]("checks that the tests took nothing of the list of Compile")
val first = taskKey[Unit]("checks that the command without a configuration left the list of the tests alone")

def subject(part: String): String = Scenario.subject(part)

def schema(part: String): SchemaRegistration =
  SchemaRegistration(subject(part), file("schemas").getAbsoluteFile / "note.avsc")

def versions(part: String): String = Scenario.versions(subject(part))

def absent(part: String): Unit = Scenario.expect(s"$part is not registered", versions(part).contains("40401"), true)

lazy val own = project.settings(
  schemaRegistryUrls                 := Seq(Scenario.proxy.url),
  schemaRegistryRegistrations        := Seq(schema("common")),
  Test / schemaRegistryRegistrations := Seq(schema("of-tests")),
  first                              := Def.uncached {
    Scenario.expect("the common list", versions("common"), "[1]")
    absent("of-tests")
    Scenario.proxy.reset()
  },
  both                               := Def.uncached {
    Scenario.expect("writes of the tests", Scenario.writes, 1)
    Scenario.expect("the common list", versions("common"), "[1]")
    Scenario.expect("the list of the tests", versions("of-tests"), "[1]")
  },
)

lazy val compileOnly = project.settings(
  schemaRegistryUrls                    := Seq(Scenario.spare.url),
  Compile / schemaRegistryRegistrations := Seq(schema("of-compile")),
  alone                                 := Def.uncached {
    absent("of-compile")
    Scenario.expect("requests", Scenario.spare.requests, Seq.empty)
    val logs = ((ThisBuild / baseDirectory).value / "target" ** "out").get()
      .filter(file => file.isFile && file.getPath.toLowerCase.contains("compileonly"))
      .map(IO.read(_))
      .mkString("\n")
    Scenario.expect("a warning about the empty list", logs.contains("the list of registrations is empty"), true)
  },
)

lazy val general = project.settings(
  schemaRegistryUrls          := Seq(Scenario.proxy.url),
  schemaRegistryRegistrations := Seq(schema("general")),
  schemaRegistryNormalize     := true,
  both                        := Def.uncached {
    Scenario.expect("the list of the project, taken by the tests", versions("general"), "[1]")
    Scenario.expect("writes that ask to normalize", Scenario.proxy.targets.count(_.endsWith("/versions?normalize=true")), 1)
  },
)

lazy val apart = project.settings(
  schemaRegistryUrls                 := Seq(Scenario.proxy.url),
  Test / schemaRegistryRegistrations := Seq(schema("only-tests")),
  Compile / schemaRegistryNormalize  := true,
  both                               := Def.uncached {
    Scenario.expect("the list of the tests", versions("only-tests"), "[1]")
    Scenario.expect("writes that ask to normalize", Scenario.proxy.targets.count(_.endsWith("/versions?normalize=true")), 0)
  },
)

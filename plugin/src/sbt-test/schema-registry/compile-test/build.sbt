val seed     = taskKey[Unit]("registers the schema of the main sources and the schema of the tests")
val check    = taskKey[Unit]("checks the files and the requests of the last download")
val both     = taskKey[Unit]("downloads for the main sources and for the tests in one run")
val clear    = taskKey[Unit]("forgets the requests seen so far")
val refused  = taskKey[Unit]("checks that the download of the tests is refused and changes nothing")

def subject(part: String): String = Scenario.subject(part)

def file(part: String): String = s"${subject(part)}-1.avsc"

def schemaRequests(proxy: RegistryProxy): Int = proxy.requests.count(_.matches("/subjects/[^/]+/versions/[^/]+"))

def forget(): Unit = {
  Scenario.proxy.reset()
  Scenario.spare.reset()
}

def shared = Seq(
  schemaRegistryUrls     := Seq(Scenario.proxy.url),
  schemaRegistrySubjects := Seq(RegistrySubject.latest(subject("order"))),
)

def ownTests = shared :+ (Test / schemaRegistrySubjects := Seq(RegistrySubject.latest(subject("test-order"))))

lazy val testsFirst = project.settings(
  ownTests,
  check := Def.uncached {
    Scenario.expect("files of the tests", Scenario.files(target.value / "test-schemas"), Seq(file("test-order")))
    Scenario.expect("the folder of the main sources", (target.value / "schemas").exists, false)
    Scenario.expect("schema requests", schemaRequests(Scenario.proxy), 1)
    forget()
  },
)

lazy val mainFirst = project.settings(
  ownTests,
  check := Def.uncached {
    Scenario.expect("files of the main sources", Scenario.files(target.value / "schemas"), Seq(file("order")))
    Scenario.expect("the folder of the tests", (target.value / "test-schemas").exists, false)
    Scenario.expect("schema requests", schemaRequests(Scenario.proxy), 1)
    forget()
  },
)

lazy val compileOnly = project.settings(
  schemaRegistryUrls               := Seq(Scenario.proxy.url),
  Compile / schemaRegistrySubjects := Seq(RegistrySubject.latest(subject("order"))),
  check                            := Def.uncached {
    val logs = ((ThisBuild / baseDirectory).value / "target" ** "out").get()
      .filter(log => log.getPath.toLowerCase.contains("compileonly") && log.getPath.contains("schemaRegistry"))
    Scenario.expect("requests", Scenario.proxy.requests, Seq.empty)
    Scenario.expect("files of the tests", Scenario.files(target.value / "test-schemas"), Seq.empty)
    Scenario.expect("a warning about the empty list", logs.exists(IO.read(_).contains("the list of subjects is empty")), true)
    forget()
  },
)

lazy val inherited = project.settings(
  shared,
  check := Def.uncached {
    Scenario.expect("files of the tests", Scenario.files(target.value / "test-schemas"), Seq(file("order")))
    Scenario.expect("the folder of the main sources", (target.value / "schemas").exists, false)
    Scenario.expect("schema requests", schemaRequests(Scenario.proxy), 1)
    forget()
  },
)

lazy val defaultFolder = project.settings(
  shared,
  schemaRegistryTargetFolder := target.value / "schemas",
  check                      := Def.uncached {
    Scenario.expect("files of the tests", Scenario.files(target.value / "test-schemas"), Seq(file("order")))
    Scenario.expect("the folder of the main sources", (target.value / "schemas").exists, false)
    forget()
  },
)

lazy val otherRegistry = project.settings(
  shared,
  Test / schemaRegistryUrls := Seq(Scenario.spare.url),
  check                     := Def.uncached {
    Scenario.expect("requests of the main sources", schemaRequests(Scenario.proxy), 1)
    Scenario.expect("requests of the tests", schemaRequests(Scenario.spare), 1)
    forget()
  },
)

lazy val compileRegistry = project.settings(
  shared,
  Compile / schemaRegistryUrls := Seq(Scenario.spare.url),
  check                        := Def.uncached {
    Scenario.expect("requests to the address of the project", schemaRequests(Scenario.proxy), 1)
    Scenario.expect("requests to the address of Compile", Scenario.spare.requests, Seq.empty)
    forget()
  },
)

lazy val oneFolder = project.settings(
  shared,
  schemaRegistryTargetFolder := baseDirectory.value / "both",
  both                       := Def.uncached {
    val main     = (Compile / schemaRegistrySchemaFiles).value
    val tests    = (Test / schemaRegistrySchemaFiles).value
    val expected = Seq(baseDirectory.value / "both" / file("order"))
    Scenario.expect("files of the main sources", main, expected)
    Scenario.expect("files of the tests", tests, expected)
    Scenario.expect("schema requests", schemaRequests(Scenario.proxy), 1)
    forget()
  },
)

lazy val conflict = project.settings(
  ownTests,
  schemaRegistryTargetFolder := baseDirectory.value / "one",
  refused                    := Def.uncached {
    val messages = (Test / schemaRegistryDownload).result.value match {
      case Result.Inc(incomplete) => Incomplete.allExceptions(incomplete).map(_.getMessage).mkString("\n")
      case Result.Value(_)        => sys.error("the download of the tests succeeded")
    }
    Scenario.expect("the key to set is named", messages.contains("Test / schemaRegistryTargetFolder"), true)
    Scenario.expect("requests", Scenario.proxy.requests, Seq.empty)
    Scenario.expect("files", Scenario.files(baseDirectory.value / "one"), Seq(file("order")))
  },
)

seed  := Def.uncached {
  Scenario.register(subject("order"), "AVRO", Scenario.record("Order"))
  Scenario.register(subject("test-order"), "AVRO", Scenario.record("TestOrder"))
  forget()
}
clear := Def.uncached(forget())

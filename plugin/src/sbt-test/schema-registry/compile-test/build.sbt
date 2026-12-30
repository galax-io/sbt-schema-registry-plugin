val seed     = taskKey[Unit]("registers the schema of the main sources and the schema of the tests")
val check    = taskKey[Unit]("checks the files and the requests of the last download")
val both     = taskKey[Unit]("downloads for the main sources and for the tests in one run")
val clear    = taskKey[Unit]("forgets the requests seen so far")
val refused  = taskKey[Unit]("checks that the download of the tests is refused and changes nothing")
val returned = taskKey[Unit]("checks the files that the download returns")
val remember = taskKey[Unit]("keeps what the folder holds")
val main     = taskKey[Unit]("checks what the download of the main sources did")
val guard    = taskKey[Unit]("lets the guarded registry answer only the authentication of Compile")
val together = taskKey[Unit]("checks that Compile holds the files of both subjects")
val cleaned  = taskKey[Unit]("checks that Compile removed the file it no longer needs")

lazy val guarded: RegistryProxy = new RegistryProxy(Scenario.registry)

def subject(part: String): String = Scenario.subject(part)

def file(part: String): String = s"${subject(part)}-1.avsc"

def contents(folder: File): String =
  IO.listFiles(folder).toSeq.sortBy(_.getName).map(file => s"${file.getName}\n${IO.read(file)}").mkString("\n")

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
    Scenario.expect("schema requests", Scenario.schemaRequests(Scenario.proxy), 1)
    forget()
  },
  returned := Def.uncached {
    val files = (Test / schemaRegistrySchemaFiles).value
    Scenario.expect("files of the tests", files, Seq(target.value / "test-schemas" / file("test-order")))
    forget()
  },
)

lazy val mainFirst = project.settings(
  ownTests,
  check := Def.uncached {
    Scenario.expect("files of the main sources", Scenario.files(target.value / "schemas"), Seq(file("order")))
    Scenario.expect("the folder of the tests", (target.value / "test-schemas").exists, false)
    Scenario.expect("schema requests", Scenario.schemaRequests(Scenario.proxy), 1)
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
  main                             := Def.uncached {
    Scenario.expect("files of the main sources", Scenario.files(target.value / "schemas"), Seq(file("order")))
    forget()
  },
)

lazy val inherited = project.settings(
  shared,
  check := Def.uncached {
    Scenario.expect("files of the tests", Scenario.files(target.value / "test-schemas"), Seq(file("order")))
    Scenario.expect("the folder of the main sources", (target.value / "schemas").exists, false)
    Scenario.expect("schema requests", Scenario.schemaRequests(Scenario.proxy), 1)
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
    Scenario.expect("requests of the main sources", Scenario.schemaRequests(Scenario.proxy), 1)
    Scenario.expect("requests of the tests", Scenario.schemaRequests(Scenario.spare), 1)
    forget()
  },
)

lazy val compileRegistry = project.settings(
  shared,
  Compile / schemaRegistryUrls := Seq(Scenario.spare.url),
  check                        := Def.uncached {
    Scenario.expect("requests to the address of the project", Scenario.schemaRequests(Scenario.proxy), 1)
    Scenario.expect("requests to the address of Compile", Scenario.spare.requests, Seq.empty)
    forget()
  },
  main                         := Def.uncached {
    Scenario.expect("requests to the address of the project", Scenario.proxy.requests, Seq.empty)
    Scenario.expect("requests to the address of Compile", Scenario.schemaRequests(Scenario.spare), 1)
    forget()
  },
)

lazy val compileKeys = project.settings(
  shared,
  schemaRegistryUrls                   := Seq(guarded.url),
  Compile / schemaRegistryTargetFolder := baseDirectory.value / "main",
  Compile / schemaRegistryCleanup      := true,
  Compile / schemaRegistryTimeout      := scala.concurrent.duration.FiniteDuration(7, "seconds"),
  Compile / schemaRegistryAuth         := Some(SchemaRegistryAuth.BasicAuth("reader", "of-compile")),
  Compile / schemaRegistryProperties   := Map("of.compile" -> "yes"),
  Compile / schemaRegistryParallelism  := 7,
  Compile / schemaRegistryRetries      := 7,
  check                                := Def.uncached {
    Scenario.expect("folder of the tests", (Test / schemaRegistryTargetFolder).value, target.value / "test-schemas")
    Scenario.expect("cleanup of the tests", (Test / schemaRegistryCleanup).value, false)
    Scenario.expect("timeout of the tests", (Test / schemaRegistryTimeout).value.toSeconds, 60L)
    Scenario.expect("authentication of the tests", (Test / schemaRegistryAuth).value.isDefined, false)
    Scenario.expect("properties of the tests", (Test / schemaRegistryProperties).value, Map.empty[String, String])
    Scenario.expect("parallelism of the tests", (Test / schemaRegistryParallelism).value, 4)
    Scenario.expect("retries of the tests", (Test / schemaRegistryRetries).value, 3)
    Scenario.expect("retries of the main sources", (Compile / schemaRegistryRetries).value, 7)
  },
  guard                                := Def.uncached {
    val login = java.util.Base64.getEncoder.encodeToString("reader:of-compile".getBytes("UTF-8"))
    guarded.requireAuthorization(s"Basic $login")
  },
  together                             := Def.uncached {
    Scenario.expect("files of the main sources", Scenario.files(baseDirectory.value / "main"), Seq(file("order"), file("test-order")))
  },
  cleaned                              := Def.uncached {
    Scenario.expect("files of the main sources", Scenario.files(baseDirectory.value / "main"), Seq(file("order")))
  },
)

lazy val ownTarget = project.settings(
  shared,
  Test / target := baseDirectory.value / "test-target",
  check         := Def.uncached {
    val folder = (Test / schemaRegistryTargetFolder).value
    Scenario.expect("folder of the tests", folder, baseDirectory.value / "test-target" / "test-schemas")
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
    Scenario.expect("schema requests", Scenario.schemaRequests(Scenario.proxy), 1)
    forget()
  },
  returned                   := Def.uncached {
    Scenario.expect("files", Scenario.files(baseDirectory.value / "both"), Seq(file("order")))
    Scenario.expect("schema requests of the tests alone", Scenario.schemaRequests(Scenario.proxy), 1)
    forget()
  },
)

lazy val conflict = project.settings(
  ownTests,
  schemaRegistryTargetFolder := baseDirectory.value / "one",
  remember                   := Def.uncached {
    IO.write(baseDirectory.value / "before.txt", contents(baseDirectory.value / "one"))
  },
  refused                    := Def.uncached {
    val messages = (Test / schemaRegistryDownload).result.value match {
      case Result.Inc(incomplete) => Incomplete.allExceptions(incomplete).map(_.getMessage).mkString("\n")
      case Result.Value(_)        => sys.error("the download of the tests succeeded")
    }
    Scenario.expect("the key to set is named", messages.contains("Test / schemaRegistryTargetFolder"), true)
    Scenario.expect("requests", Scenario.proxy.requests, Seq.empty)
    Scenario.expect("files", Scenario.files(baseDirectory.value / "one"), Seq(file("order")))
    Scenario.expect("content of the files", contents(baseDirectory.value / "one"), IO.read(baseDirectory.value / "before.txt"))
  },
)

lazy val remedied = project.settings(
  ownTests,
  schemaRegistryTargetFolder        := baseDirectory.value / "main",
  Test / schemaRegistryTargetFolder := baseDirectory.value / "tests",
  check                             := Def.uncached {
    Scenario.expect("files of the main sources", Scenario.files(baseDirectory.value / "main"), Seq(file("order")))
    Scenario.expect("files of the tests", Scenario.files(baseDirectory.value / "tests"), Seq(file("test-order")))
    forget()
  },
)

seed  := Def.uncached {
  Scenario.register(subject("order"), "AVRO", Scenario.record("Order"))
  Scenario.register(subject("test-order"), "AVRO", Scenario.record("TestOrder"))
  forget()
}
clear := Def.uncached(forget())

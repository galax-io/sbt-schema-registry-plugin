val seed     = taskKey[Unit]("registers a price that the schema of the build cannot replace and forgets the requests")
val cycled   = taskKey[Unit]("checks that a cycle is named and nothing is asked")
val orphaned = taskKey[Unit]("checks that a sibling that is missing asks for a version")
val broken   = taskKey[Unit]("checks that every mistake of the build is named at once")
val partial  = taskKey[Unit]("checks what a refused schema stops")
val quiet    = taskKey[Unit]("checks that an empty list warns and asks nothing")
val lose     = taskKey[Unit]("makes the answer to the next write be lost")
val once     = taskKey[Unit]("checks that a write whose answer was lost was looked up and not sent again")
val absent   = taskKey[Unit]("checks that a version the registry does not have is named")
val closed   = taskKey[Unit]("checks that a subject that is read only is told as the registry tells it")
val refuse   = taskKey[Unit]("makes the first address refuse every write")
val lock     = taskKey[Unit]("makes the subject read only")
val moved    = taskKey[Unit]("checks that the write went on to the next address")

def subject(part: String): String = Scenario.subject(part)

def schemas: Def.Initialize[File] = Def.setting((ThisBuild / baseDirectory).value / "schemas")

def failure(outcome: Result[Unit]): String = outcome match {
  case Result.Inc(incomplete) => Incomplete.allExceptions(incomplete).map(_.getMessage).mkString("\n")
  case Result.Value(_)        => sys.error("the registration succeeded")
}

def names(message: String, parts: String*): Unit =
  parts.foreach(part => Scenario.expect(s"'$part' in $message", message.contains(part), true))

def silent(): Unit = Scenario.expect("requests", Scenario.proxy.requests, Seq.empty)

def throughProxy: Def.Setting[Seq[String]] = schemaRegistryUrls := Seq(Scenario.proxy.url)

lazy val cycle = project.settings(
  throughProxy,
  schemaRegistryRegistrations := Seq(
    SchemaRegistration(subject("a"), schemas.value / "a.avsc", Seq(SchemaReference("it.B", subject("b")))),
    SchemaRegistration(subject("b"), schemas.value / "b.avsc", Seq(SchemaReference("it.A", subject("a")))),
  ),
  cycled                      := Def.uncached {
    Seq(
      schemaRegistryRegister.result.value,
      schemaRegistryTestCompatibility.result.value,
      schemaRegistryValidate.result.value,
    ).foreach(outcome => names(failure(outcome), "cycle", subject("a"), subject("b")))
    silent()
  },
)

lazy val orphan = project.settings(
  throughProxy,
  schemaRegistryRegistrations := Seq(
    SchemaRegistration(subject("line"), schemas.value / "line.avsc", Seq(SchemaReference("it.Price", subject("price")))),
  ),
  orphaned                    := Def.uncached {
    names(failure(schemaRegistryRegister.result.value), subject("price"), "version")
    silent()
  },
)

lazy val mistaken = project.settings(
  throughProxy,
  schemaRegistryRegistrations := Seq(
    SchemaRegistration(subject("note"), schemas.value / "note.avsc"),
    SchemaRegistration(subject("note"), schemas.value / "note.avsc"),
    SchemaRegistration(subject("gone"), schemas.value / "gone.avsc"),
    SchemaRegistration(subject("odd"), schemas.value / "note.txt"),
    SchemaRegistration("..", schemas.value / "note.avsc"),
  ),
  broken                      := Def.uncached {
    names(failure(schemaRegistryRegister.result.value), subject("note"), "gone.avsc", "note.txt", "'..'")
    silent()
  },
)

lazy val refused = project.settings(
  throughProxy,
  schemaRegistryRegistrations := Seq(
    SchemaRegistration(subject("bill"), schemas.value / "bill.avsc", Seq(SchemaReference("it.Line", subject("line")))),
    SchemaRegistration(subject("line"), schemas.value / "line.avsc", Seq(SchemaReference("it.Price", subject("price")))),
    SchemaRegistration(subject("price"), schemas.value / "price.avsc"),
    SchemaRegistration(subject("note"), schemas.value / "note.avsc"),
  ),
  partial                     := Def.uncached {
    names(
      failure(schemaRegistryRegister.result.value),
      subject("price"),
      "incompatible",
      s"${subject("line")} is not registered: it refers to ${subject("price")}, which is not",
      s"${subject("bill")} is not registered: it refers to ${subject("line")}, which is not",
    )
    Scenario.expect("versions of note", Scenario.versions(subject("note")), "[1]")
    Scenario.expect("versions of price", Scenario.versions(subject("price")), "[1]")
    Scenario.expect("line is not registered", Scenario.versions(subject("line")).contains("40401"), true)
    Scenario.expect("bill is not registered", Scenario.versions(subject("bill")).contains("40401"), true)
    Scenario.expect("writes", Scenario.writes, 2)
    Scenario.proxy.reset()
  },
)

lazy val empty = project.settings(
  throughProxy,
  quiet := Def.uncached {
    val logs = ((ThisBuild / baseDirectory).value / "target" ** "out").get().filter(_.isFile).map(IO.read(_)).mkString("\n")
    Scenario.expect("a warning about the empty list", logs.contains("the list of registrations is empty"), true)
    silent()
  },
)

lazy val lost = project.settings(
  schemaRegistryUrls          := Seq(Scenario.proxy.url, Scenario.spare.url),
  schemaRegistryRegistrations := Seq(SchemaRegistration(subject("lost"), schemas.value / "note.avsc")),
  once                        := Def.uncached {
    Scenario.expect("versions", Scenario.versions(subject("lost")), "[1]")
    Scenario.expect("writes", Scenario.writes(Scenario.proxy) + Scenario.writes(Scenario.spare), 1)
    Scenario.expect("a lookup", Scenario.lookups(Scenario.proxy) + Scenario.lookups(Scenario.spare) >= 1, true)
  },
)

lazy val vanished = project.settings(
  throughProxy,
  schemaRegistryRegistrations := Seq(
    SchemaRegistration(subject("line2"), schemas.value / "line.avsc", Seq(SchemaReference("it.Price", subject("price"), 99))),
  ),
  absent                      := Def.uncached {
    names(failure(schemaRegistryRegister.result.value), subject("line2"))
    names(failure(schemaRegistryTestCompatibility.result.value), subject("line2"))
    names(failure(schemaRegistryValidate.result.value), subject("line2"), s"version 99 of ${subject("price")}")
    Scenario.expect("line2 is not registered", Scenario.versions(subject("line2")).contains("40401"), true)
  },
)

lazy val locked = project.settings(
  throughProxy,
  schemaRegistryRegistrations := Seq(SchemaRegistration(subject("locked"), schemas.value / "note.avsc")),
  lock                        := Def.uncached {
    Scenario.mode(subject("locked"), "READONLY")
  },
  closed                      := Def.uncached {
    names(failure(schemaRegistryRegister.result.value), subject("locked"), "read-only")
  },
)

lazy val unwell = project.settings(
  schemaRegistryUrls          := Seq(Scenario.proxy.url, Scenario.spare.url),
  schemaRegistryRegistrations := Seq(SchemaRegistration(subject("moved"), schemas.value / "note.avsc")),
  refuse                      := Def.uncached {
    Scenario.proxy.reset()
    Scenario.spare.reset()
    Scenario.proxy.fail("/subjects/[^/]+/versions", 503)
  },
  moved                       := Def.uncached {
    Scenario.expect("versions", Scenario.versions(subject("moved")), "[1]")
    Scenario.expect("writes to the first address", Scenario.writes(Scenario.proxy), 1)
    Scenario.expect("writes to the next one", Scenario.writes(Scenario.spare), 1)
    Scenario.proxy.restore()
  },
)

lazy val root = (project in file(".")).settings(
  seed := Def.uncached {
    Scenario.register(
      subject("price"),
      "AVRO",
      """{"type":"record","name":"Price","namespace":"it","fields":[{"name":"amount","type":"string"}]}""",
    )
    Scenario.proxy.reset()
  },
  lose := Def.uncached {
    Scenario.proxy.reset()
    Scenario.spare.reset()
    Scenario.proxy.loseAnswer("/subjects/[^/]+/versions", times = 1)
  },
)

val seed    = taskKey[Unit]("registers what the references with a version point at and forgets the requests")
val alone = taskKey[Unit]("checks that linked schemas of the build parse without a request")
val fetched = taskKey[Unit]("checks that each referred version was read once and nothing was written")
val broken  = taskKey[Unit]("checks that every schema that does not parse is named with its file")

def subject(part: String): String = Scenario.subject(part)

def schemas: Def.Initialize[File] = Def.setting((ThisBuild / baseDirectory).value / "schemas")

def linked(folder: File, prefix: String, extension: String, line: String, money: String): Seq[SchemaRegistration] = Seq(
  SchemaRegistration(subject(s"$prefix-order"), folder / s"order.$extension", Seq(SchemaReference(line, subject(s"$prefix-line")))),
  SchemaRegistration(subject(s"$prefix-line"), folder / s"line.$extension", Seq(SchemaReference(money, subject(s"$prefix-money")))),
  SchemaRegistration(subject(s"$prefix-money"), folder / s"money.$extension"),
)

def logs(base: File): String = (base / "target" ** "out").get().filter(_.isFile).map(IO.read(_)).mkString("\n")

lazy val all = project.settings(
  schemaRegistryUrls          := Seq(Scenario.proxy.url),
  schemaRegistryRegistrations :=
    linked(schemas.value, "a", "avsc", "it.Line", "it.Money") ++
      linked(schemas.value, "p", "proto", "line.proto", "money.proto") ++
      linked(schemas.value, "j", "json", "line.json", "money.json"),
  alone                     := Def.uncached {
    val log = logs((ThisBuild / baseDirectory).value)
    for {
      prefix <- Seq("a", "p", "j")
      part   <- Seq("money", "line", "order")
    } Scenario.expect(s"$prefix-$part is valid", log.contains(s"${subject(s"$prefix-$part")}: valid"), true)
    Scenario.expect("requests", Scenario.proxy.requests, Seq.empty)
  },
)

lazy val versioned = project.settings(
  schemaRegistryUrls          := Seq(Scenario.proxy.url),
  schemaRegistryRegistrations := Seq(
    SchemaRegistration(subject("total"), schemas.value / "total.avsc", Seq(SchemaReference("it.Line", subject("line"), 1))),
    SchemaRegistration(subject("total-too"), schemas.value / "total.avsc", Seq(SchemaReference("it.Line", subject("line"), 1))),
  ),
  fetched                     := Def.uncached {
    Scenario.expect("versions read", Scenario.schemaRequests, 2)
    Scenario.expect("requests", Scenario.proxy.requests.size, 2)
  },
)

lazy val wrong = project.settings(
  schemaRegistryUrls          := Seq(Scenario.proxy.url),
  schemaRegistryRegistrations := Seq(
    SchemaRegistration(subject("bad-avro"), schemas.value / "bad.avsc"),
    SchemaRegistration(subject("bad-proto"), schemas.value / "bad.proto"),
  ),
  broken                      := Def.uncached {
    val message = schemaRegistryValidate.result.value match {
      case Result.Inc(incomplete) => Incomplete.allExceptions(incomplete).map(_.getMessage).mkString("\n")
      case Result.Value(_)        => sys.error("the schemas passed")
    }
    Seq("bad.avsc", "bad.proto", subject("bad-avro"), subject("bad-proto")).foreach { part =>
      Scenario.expect(s"'$part' in $message", message.contains(part), true)
    }
  },
)

lazy val root = (project in file(".")).settings(
  seed := Def.uncached {
    val money = IO.read(schemas.value / "money.avsc")
    Scenario.register(subject("money"), "AVRO", money)
    Scenario.register(subject("line"), "AVRO", IO.read(schemas.value / "line.avsc"), Ref("it.Money", subject("money")))
    Scenario.proxy.reset()
  },
)

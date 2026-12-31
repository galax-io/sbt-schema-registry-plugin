val seed       = taskKey[Unit]("registers the subjects the checks are made against and forgets the requests")
val evolve     = taskKey[Unit]("changes money in every format in a compatible way and forgets the requests")
val compatible = taskKey[Unit]("checks that linked schemas pass and nothing is written")
val mixed      = taskKey[Unit]("checks that every schema is checked and each incompatible one is named")
val since      = taskKey[Unit]("checks that a transitive level is obeyed")
val missing    = taskKey[Unit]("checks that a schema whose sibling is not registered is told as not checked")
val cutOff     = taskKey[Unit]("makes the registry fail every compatibility check")
val broken     = taskKey[Unit]("checks that the full cause of a failed check is in the log")

def subject(part: String): String = Scenario.subject(part)

def schemas: Def.Initialize[File] = Def.setting((ThisBuild / baseDirectory).value / "schemas")

def changed: Def.Initialize[File] = Def.setting((ThisBuild / baseDirectory).value / "changed")

def throughProxy: Def.Setting[Seq[String]] = schemaRegistryUrls := Seq(Scenario.proxy.url)

def linked(folder: File, prefix: String, extension: String, line: String, money: String): Seq[SchemaRegistration] = Seq(
  SchemaRegistration(subject(s"$prefix-order"), folder / s"order.$extension", Seq(SchemaReference(line, subject(s"$prefix-line")))),
  SchemaRegistration(subject(s"$prefix-line"), folder / s"line.$extension", Seq(SchemaReference(money, subject(s"$prefix-money")))),
  SchemaRegistration(subject(s"$prefix-money"), folder / s"money.$extension"),
)

def record(name: String, fields: String*): String =
  s"""{"type":"record","name":"$name","namespace":"it","fields":[${fields.mkString(",")}]}"""

def field(name: String, fieldType: String): String = s"""{"name":"$name","type":"$fieldType"}"""

def logs(base: File): String = (base / "target" ** "out").get().filter(_.isFile).map(IO.read(_)).mkString("\n")

def says(log: String, text: String): Unit = Scenario.expect(s"'$text' in the log", log.contains(text), true)

def failure(outcome: Result[Unit]): String = outcome match {
  case Result.Inc(incomplete) => Incomplete.allExceptions(incomplete).map(_.getMessage).mkString("\n")
  case Result.Value(_)        => sys.error("the check succeeded")
}

lazy val avro = project.settings(
  throughProxy,
  schemaRegistryRegistrations := linked(schemas.value, "a", "avsc", "it.Line", "it.Money"),
)

lazy val proto = project.settings(
  throughProxy,
  schemaRegistryRegistrations := linked(schemas.value, "p", "proto", "line.proto", "money.proto"),
)

lazy val jsonSchemas = project.settings(
  throughProxy,
  schemaRegistryRegistrations := linked(schemas.value, "j", "json", "line.json", "money.json"),
)

lazy val incompatible = project.settings(
  throughProxy,
  schemaRegistryRegistrations := Seq("price", "name", "tag").map(part =>
    SchemaRegistration(subject(part), changed.value / s"$part.avsc"),
  ),
  mixed                       := Def.uncached {
    val message = failure(schemaRegistryTestCompatibility.result.value)
    Seq("price", "name").foreach(part => says(message, s"${subject(part)}: incompatible: "))
    says(message, "errorType")
    Scenario.expect("the compatible one is not among the failures", message.contains(subject("tag")), false)
    says(logs((ThisBuild / baseDirectory).value), s"${subject("tag")}: compatible")
  },
)

lazy val transitive = project.settings(
  throughProxy,
  schemaRegistryRegistrations := Seq(SchemaRegistration(subject("history"), changed.value / "history.avsc")),
  since                       := Def.uncached {
    says(failure(schemaRegistryTestCompatibility.result.value), s"${subject("history")}: incompatible: ")
  },
)

lazy val unregistered = project.settings(
  throughProxy,
  schemaRegistryRegistrations := linked(schemas.value, "u", "avsc", "it.Line", "it.Money"),
  missing                     := Def.uncached {
    val log = logs((ThisBuild / baseDirectory).value)
    val warnings = log.linesIterator.filter(_.contains("warn")).mkString("\n")
    says(warnings, s"${subject("u-line")} is not checked")
    says(warnings, s"${subject("u-order")} is not checked")
    Scenario.expect("writes", Scenario.writes, 0)
    Scenario.expect("versions of money", Scenario.versions(subject("u-money")).contains("40401"), true)
  },
)

lazy val cut = project.settings(
  throughProxy,
  schemaRegistryRetries       := 0,
  schemaRegistryRegistrations := Seq(SchemaRegistration(subject("tag"), changed.value / "tag.avsc")),
  cutOff                      := Def.uncached {
    Scenario.proxy.fail("/compatibility/.*", 500)
  },
  broken                      := Def.uncached {
    says(failure(schemaRegistryTestCompatibility.result.value), "500")
    says(logs((ThisBuild / baseDirectory).value), "at io.confluent.kafka.schemaregistry.client.rest.RestService")
  },
)

lazy val root = (project in file(".")).settings(
  seed       := Def.uncached {
    Scenario.register(subject("price"), "AVRO", record("Price", field("amount", "long")))
    Scenario.register(subject("name"), "AVRO", record("Name", field("first", "string")))
    Scenario.register(subject("tag"), "AVRO", record("Tag", field("text", "string")))
    Scenario.register(subject("history"), "AVRO", record("History", field("a", "int")))
    Scenario.register(
      subject("history"),
      "AVRO",
      record("History", field("a", "int"), """{"name":"b","type":"string","default":""}"""),
    )
    Scenario.compatibility(subject("history"), "BACKWARD_TRANSITIVE")
    Scenario.proxy.reset()
  },
  evolve     := Def.uncached {
    IO.write(
      schemas.value / "money.avsc",
      record("Money", field("amount", "long"), """{"name":"currency","type":"string","default":"EUR"}"""),
    )
    IO.write(schemas.value / "money.proto", "syntax = \"proto3\";\npackage it;\nmessage Money { int64 amount = 1; string currency = 2; }\n")
    IO.write(schemas.value / "money.json", """{"title":"Money","description":"an amount","type":"object","properties":{"amount":{"type":"integer"}}}""")
    Scenario.proxy.reset()
  },
  compatible := Def.uncached {
    val log = logs((ThisBuild / baseDirectory).value)
    for {
      prefix <- Seq("a", "p", "j")
      part   <- Seq("money", "line", "order")
    } {
      says(log, s"${subject(s"$prefix-$part")}: compatible")
      Scenario.expect(s"versions of $prefix-$part", Scenario.versions(subject(s"$prefix-$part")), "[1]")
    }
    says(log, s"${subject("a-money")} differs from its latest version 1")
    Scenario.expect("writes", Scenario.writes, 0)
  },
)

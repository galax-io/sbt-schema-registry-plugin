val seed      = taskKey[Unit]("registers a subject with two versions and forgets the requests")
val check     = taskKey[Unit]("checks what the registration did")
val unchanged = taskKey[Unit]("checks that a repeat made no version")
val evolve    = taskKey[Unit]("adds a field to the schema of money and forgets the requests")
val evolved   = taskKey[Unit]("checks that the change gave new versions to money and to what refers to it")
val shuffle   = taskKey[Unit]("writes the keys of a JSON Schema in another order")
val shuffled  = taskKey[Unit]("checks that without normalizing another order is another version")

def subject(part: String): String = Scenario.subject(part)

def reference(name: String, part: String, version: Int): String =
  s"""{"name":"$name","subject":"${subject(part)}","version":$version}"""

def versions(part: String, expected: String): Unit =
  Scenario.expect(s"versions of $part", Scenario.versions(subject(part)), expected)

def refers(part: String, version: Int, name: String, to: String, toVersion: Int): Unit = {
  val answer = Scenario.version(subject(part), version)
  Scenario.expect(s"the reference of $part $version in $answer", answer.contains(reference(name, to, toVersion)), true)
}

def schemas: Def.Initialize[File] = Def.setting((ThisBuild / baseDirectory).value / "schemas")

def logged(base: File, parts: Seq[String]): Unit = {
  val logs = (base / "target" ** "out").get().filter(_.isFile).map(IO.read(_)).mkString("\n")
  parts.foreach(part => Scenario.expect(s"the log line of $part", logs.contains(s"${subject(part)}: version 1, id "), true))
}

def throughProxy: Def.Setting[Seq[String]] = schemaRegistryUrls := Seq(Scenario.proxy.url)

lazy val avro = project.settings(
  throughProxy,
  schemaRegistryRegistrations := Seq(
    SchemaRegistration(subject("order"), schemas.value / "order.avsc", Seq(SchemaReference("it.Line", subject("line")))),
    SchemaRegistration(subject("line"), schemas.value / "line.avsc", Seq(SchemaReference("it.Money", subject("money")))),
    SchemaRegistration(subject("money"), schemas.value / "money.avsc"),
  ),
  check                       := Def.uncached {
    Seq("money", "line", "order").foreach(versions(_, "[1]"))
    refers("order", 1, "it.Line", "line", 1)
    refers("line", 1, "it.Money", "money", 1)
    Scenario.expect("writes", Scenario.writes, 3)
    Scenario.expect("lookups", Scenario.lookups(Scenario.proxy), 0)
    logged((ThisBuild / baseDirectory).value, Seq("money", "line", "order"))
    Scenario.proxy.reset()
  },
  unchanged                   := Def.uncached {
    Seq("money", "line", "order").foreach(versions(_, "[1]"))
    Scenario.proxy.reset()
  },
  evolved                     := Def.uncached {
    Seq("money", "line", "order").foreach(versions(_, "[1,2]"))
    refers("order", 2, "it.Line", "line", 2)
    refers("line", 2, "it.Money", "money", 2)
    Scenario.proxy.reset()
  },
)

lazy val proto = project.settings(
  throughProxy,
  schemaRegistryRegistrations := Seq(
    SchemaRegistration(subject("p-order"), schemas.value / "order.proto", Seq(SchemaReference("line.proto", subject("p-line")))),
    SchemaRegistration(subject("p-line"), schemas.value / "line.proto", Seq(SchemaReference("money.proto", subject("p-money")))),
    SchemaRegistration(subject("p-money"), schemas.value / "money.proto"),
  ),
  check                       := Def.uncached {
    Seq("p-money", "p-line", "p-order").foreach(versions(_, "[1]"))
    refers("p-order", 1, "line.proto", "p-line", 1)
    refers("p-line", 1, "money.proto", "p-money", 1)
    Scenario.expect("writes", Scenario.writes, 3)
    logged((ThisBuild / baseDirectory).value, Seq("p-money", "p-line", "p-order"))
    Scenario.proxy.reset()
  },
)

lazy val jsonSchemas = project.settings(
  throughProxy,
  schemaRegistryRegistrations := Seq(
    SchemaRegistration(subject("j-order"), schemas.value / "order.json", Seq(SchemaReference("line.json", subject("j-line")))),
    SchemaRegistration(subject("j-line"), schemas.value / "line.json", Seq(SchemaReference("money.json", subject("j-money")))),
    SchemaRegistration(subject("j-money"), schemas.value / "money.json"),
  ),
  check                       := Def.uncached {
    Seq("j-money", "j-line", "j-order").foreach(versions(_, "[1]"))
    refers("j-order", 1, "line.json", "j-line", 1)
    refers("j-line", 1, "money.json", "j-money", 1)
    Scenario.expect("writes", Scenario.writes, 3)
    logged((ThisBuild / baseDirectory).value, Seq("j-money", "j-line", "j-order"))
    Scenario.proxy.reset()
  },
  shuffle                     := Def.uncached {
    IO.write(schemas.value / "money.json", """{"type":"object","title":"Money","properties":{"amount":{"type":"integer"}}}""")
  },
  shuffled                    := Def.uncached {
    versions("j-money", "[1,2]")
    Scenario.proxy.reset()
  },
)

lazy val foreign = project.settings(
  throughProxy,
  schemaRegistryRegistrations := Seq(
    SchemaRegistration(subject("account"), schemas.value / "account.avsc", Seq(SchemaReference("it.User", subject("user"), 1))),
  ),
  check                       := Def.uncached {
    refers("account", 1, "it.User", "user", 1)
    Scenario.expect("writes", Scenario.writes, 1)
    Scenario.proxy.reset()
  },
)

lazy val typed = project.settings(
  throughProxy,
  schemaRegistryRegistrations := Seq(
    SchemaRegistration(subject("price"), schemas.value / "price.schema", kind = Some(SchemaKind.Protobuf)),
  ),
  check                       := Def.uncached {
    val answer = Scenario.version(subject("price"), 1)
    Scenario.expect(s"the type in $answer", answer.contains("\"schemaType\":\"PROTOBUF\""), true)
    Scenario.proxy.reset()
  },
)

lazy val root = (project in file(".")).settings(
  seed   := Def.uncached {
    Scenario.register(subject("user"), "AVRO", IO.read(schemas.value / "user.avsc"))
    Scenario.register(
      subject("user"),
      "AVRO",
      """{"type":"record","name":"User","namespace":"it","fields":[{"name":"name","type":"string"},{"name":"age","type":"int","default":0}]}""",
    )
    Scenario.proxy.reset()
  },
  evolve := Def.uncached {
    IO.write(
      schemas.value / "money.avsc",
      """{"type":"record","name":"Money","namespace":"it","fields":[{"name":"amount","type":"long"},{"name":"currency","type":"string","default":"EUR"}]}""",
    )
    Scenario.proxy.reset()
  },
)

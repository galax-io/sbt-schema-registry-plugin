val reorder    = taskKey[Unit]("writes the properties of every schema in another order and forgets the requests")
val registered = taskKey[Unit]("checks that only the schema that is not normalized got a version")
val checked    = taskKey[Unit]("checks that a sibling in another order was taken for the registered one")

def subject(part: String): String = Scenario.subject(part)

def schemas: Def.Initialize[File] = Def.setting((ThisBuild / baseDirectory).value / "schemas")

def shape(title: String, first: String, second: String): String =
  s"""{"title":"$title","type":"object","properties":{"$first":{"type":"integer"},"$second":{"type":"integer"}}}"""

schemaRegistryUrls          := Seq(Scenario.proxy.url)
schemaRegistryNormalize     := true
schemaRegistryRegistrations := Seq(
  SchemaRegistration(subject("line"), schemas.value / "line.json", Seq(SchemaReference("money.json", subject("money")))),
  SchemaRegistration(subject("money"), schemas.value / "money.json"),
  SchemaRegistration(subject("kept"), schemas.value / "kept.json", normalize = Some(false)),
)

reorder := Def.uncached {
  IO.write(schemas.value / "money.json", shape("Money", "cents", "amount"))
  IO.write(schemas.value / "kept.json", shape("Kept", "cents", "amount"))
  Scenario.proxy.reset()
}

registered := Def.uncached {
  Scenario.expect("versions of money", Scenario.versions(subject("money")), "[1]")
  Scenario.expect("versions of line", Scenario.versions(subject("line")), "[1]")
  Scenario.expect("versions of kept", Scenario.versions(subject("kept")), "[1,2]")
}

checked := Def.uncached {
  val logs = ((ThisBuild / baseDirectory).value / "target" ** "out").get().filter(_.isFile).map(IO.read(_)).mkString("\n")
  Scenario.expect("money is compatible", logs.contains(s"${subject("money")}: compatible"), true)
  Scenario.expect("money is taken for another", logs.contains(s"${subject("money")} differs"), false)
}

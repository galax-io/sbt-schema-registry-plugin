import sbtavrohugger.SbtAvrohugger.autoImport.*

val seed  = taskKey[Unit]("registers a record that refers to another")
val check = taskKey[Unit]("checks the schema files a code generator is given")

def subject(part: String): String = Scenario.subject(part)

schemaRegistryUrls     := Seq(Scenario.proxy.url)
schemaRegistrySubjects := Seq(RegistrySubject.pinned(subject("order"), 1))

Compile / avroSourceDirectories += schemaRegistryTargetFolder.value
Compile / avroScalaGenerate := (Compile / avroScalaGenerate).dependsOn(schemaRegistrySchemaFiles).value
Compile / sourceGenerators += (Compile / avroScalaGenerate).taskValue

seed := Def.uncached {
  Scenario.register(subject("item"), "AVRO", Scenario.record("Item"))
  Scenario.register(subject("order"), "AVRO", Scenario.record("Order", "Item"), Ref("it.Item", subject("item")))
}

check := Def.uncached {
  val folder = target.value / "schemas"
  Scenario.expect(
    "files",
    schemaRegistrySchemaFiles.value,
    Seq("item", "order").map(part => folder / s"${subject(part)}-1.avsc"),
  )
}

val seed       = taskKey[Unit]("registers the first version of a subject")
val newVersion = taskKey[Unit]("registers the second version")
val ownFile    = taskKey[Unit]("puts a file of the build into the folder of the plugin")
val keptBoth   = taskKey[Unit]("checks that both versions and the file of the build are there")
val cleaned    = taskKey[Unit]("checks that only the new version and the file of the build are left")

def subject(part: String): String = Scenario.subject(part)

val own = "notes.txt"

schemaRegistryUrls     := Seq(Scenario.proxy.url)
schemaRegistrySubjects := Seq(RegistrySubject.latest(subject("order")))

seed := Def.uncached {
  Scenario.register(subject("order"), "AVRO", Scenario.record("Order"))
}

newVersion := Def.uncached {
  Scenario.register(
    subject("order"),
    "AVRO",
    """{"type":"record","name":"Order","namespace":"it","fields":[{"name":"value","type":"string"},{"name":"note","type":"string","default":""}]}""",
  )
}

ownFile := Def.uncached {
  IO.write(schemaRegistryTargetFolder.value / own, "written by the build")
}

keptBoth := Def.uncached {
  Scenario.expect(
    "files",
    Scenario.files(schemaRegistryTargetFolder.value),
    Seq(s"${subject("order")}-1.avsc", s"${subject("order")}-2.avsc", own).sorted,
  )
}

cleaned := Def.uncached {
  Scenario.expect(
    "files",
    Scenario.files(schemaRegistryTargetFolder.value),
    Seq(s"${subject("order")}-2.avsc", own).sorted,
  )
  Scenario.expect("the file of the build", IO.read(schemaRegistryTargetFolder.value / own), "written by the build")
}

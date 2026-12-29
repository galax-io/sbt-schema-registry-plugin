val seed  = taskKey[Unit]("registers a subject")
val check = taskKey[Unit]("checks that the files are in the folder the build names")

def subject(part: String): String = Scenario.subject(part)

schemaRegistryUrls         := Seq(Scenario.proxy.url)
schemaRegistrySubjects     := Seq(RegistrySubject.pinned(subject("order"), 1))
schemaRegistryTargetFolder := baseDirectory.value / "custom" / "schemas"

seed := Def.uncached {
  Scenario.register(subject("order"), "AVRO", Scenario.record("Order"))
}

check := Def.uncached {
  Scenario.expect("files", Scenario.files(baseDirectory.value / "custom" / "schemas"), Seq(s"${subject("order")}-1.avsc"))
  Scenario.expect("the default folder", (target.value / "schemas").exists, false)
}

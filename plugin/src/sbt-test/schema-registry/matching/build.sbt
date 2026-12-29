val seed  = taskKey[Unit]("registers subjects that match the pattern and subjects that only look like them")
val check = taskKey[Unit]("checks the files and the requests of the last download")

def subject(part: String): String = Scenario.subject(part)

schemaRegistryUrls     := Seq(Scenario.proxy.url)
schemaRegistrySubjects := Seq(RegistrySubject.matching(subject("users-.*")), RegistrySubject.matching(subject("users-b.*")))

seed := Def.uncached {
  Scenario.register(subject("users-a"), "AVRO", Scenario.record("A"))
  Scenario.register(subject("users-b"), "AVRO", Scenario.record("B"))
  Scenario.register(
    subject("users-b"),
    "AVRO",
    """{"type":"record","name":"B","namespace":"it","fields":[{"name":"value","type":"string"},{"name":"note","type":"string","default":""}]}""",
  )
  Scenario.register(subject("orders"), "AVRO", Scenario.record("Orders"))
  Scenario.register(s"other-${subject("users-c")}", "AVRO", Scenario.record("C"))
}

check := Def.uncached {
  Scenario.expect(
    "files",
    Scenario.files(schemaRegistryTargetFolder.value),
    Seq(s"${subject("users-a")}-1.avsc", s"${subject("users-b")}-2.avsc"),
  )
  Scenario.expect("requests for the list of subjects", Scenario.listRequests, 1)
  Scenario.expect("schema requests", Scenario.schemaRequests, 2)
  Scenario.proxy.reset()
}

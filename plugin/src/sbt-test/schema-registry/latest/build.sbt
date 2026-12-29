val seed     = taskKey[Unit]("registers a subject with two versions, the last one with a reference")
val check    = taskKey[Unit]("checks the files and forgets the requests")
val requests = taskKey[Unit]("checks that a repeated download asked for the latest version and nothing else")

def subject(part: String): String = Scenario.subject(part)

schemaRegistryUrls     := Seq(Scenario.proxy.url)
schemaRegistrySubjects := Seq(RegistrySubject.latest(subject("root")))

seed := Def.uncached {
  Scenario.register(subject("leaf"), "AVRO", Scenario.record("Leaf"))
  Scenario.register(subject("root"), "AVRO", Scenario.record("Root", "Leaf"), Ref("it.Leaf", subject("leaf")))
}

check := Def.uncached {
  Scenario.expect(
    "files",
    Scenario.files(schemaRegistryTargetFolder.value),
    Seq(s"${subject("leaf")}-1.avsc", s"${subject("root")}-1.avsc"),
  )
  Scenario.proxy.reset()
}

requests := Def.uncached {
  Scenario.expect("requests", Scenario.proxy.requests, Seq(s"/subjects/${subject("root")}/versions/latest"))
}

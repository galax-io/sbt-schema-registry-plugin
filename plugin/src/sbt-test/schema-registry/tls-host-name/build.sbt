val seed        = taskKey[Unit]("registers a subject")
val trustByJvm  = taskKey[Unit]("makes the whole JVM trust the certificates of the proxies")
val nothingSent = taskKey[Unit]("checks that the server with the certificate of another host got no request")
val registered  = taskKey[Unit]("checks that the schema was registered")
val forget      = taskKey[Unit]("forgets the requests of the server with the certificate of another host")

def subject(part: String): String = Scenario.subject(part)

schemaRegistryUrls       := Seq(Tls.foreign.url)
schemaRegistrySubjects   := Seq(RegistrySubject.latest(subject("order")))
schemaRegistryProperties := Tls.trust

schemaRegistryRegistrations := Seq(SchemaRegistration(subject("note"), baseDirectory.value / "note.avsc"))

seed := Def.uncached {
  Scenario.register(subject("order"), "AVRO", Scenario.record("Order"))
}

trustByJvm := Def.uncached {
  Tls.trustByJvm()
}

nothingSent := Def.uncached {
  Scenario.expect("requests to the wrong host", Tls.foreign.requests, Seq.empty)
}

forget := Def.uncached {
  Tls.foreign.reset()
}

registered := Def.uncached {
  Scenario.expect("versions of note", Scenario.versions(subject("note")), "[1]")
}

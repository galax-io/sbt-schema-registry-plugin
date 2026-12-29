val seed         = taskKey[Unit]("registers a subject")
val nothingAsked = taskKey[Unit]("checks that no setting that cannot be used reached the registry")

def subject(part: String): String = Scenario.subject(part)

schemaRegistryUrls     := Seq(Scenario.proxy.url)
schemaRegistrySubjects := Seq(RegistrySubject.latest(subject("order")))

seed := Def.uncached {
  Scenario.register(subject("order"), "AVRO", Scenario.record("Order"))
}

nothingAsked := Def.uncached {
  Scenario.expect("requests", Scenario.proxy.requests, Seq.empty)
}

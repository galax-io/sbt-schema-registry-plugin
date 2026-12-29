val seed        = taskKey[Unit]("registers a subject")
val trustByJvm  = taskKey[Unit]("makes the whole JVM trust the certificates of the proxies")
val nothingSent = taskKey[Unit]("checks that the server with the certificate of another host got no request")

def subject(part: String): String = Scenario.subject(part)

schemaRegistryUrls       := Seq(Tls.foreign.url)
schemaRegistrySubjects   := Seq(RegistrySubject.latest(subject("order")))
schemaRegistryProperties := Tls.trust

seed := Def.uncached {
  Scenario.register(subject("order"), "AVRO", Scenario.record("Order"))
}

trustByJvm := Def.uncached {
  Tls.trustByJvm()
}

nothingSent := Def.uncached {
  Scenario.expect("requests to the wrong host", Tls.foreign.requests, Seq.empty)
}

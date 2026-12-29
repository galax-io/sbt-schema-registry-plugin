val seed          = taskKey[Unit]("registers a subject")
val trustByJvm    = taskKey[Unit]("makes the whole JVM trust the certificates of the proxies")
val identifyByJvm = taskKey[Unit]("makes the whole JVM show the certificate of the client")
val answered      = taskKey[Unit]("checks that the registry that asks for a certificate was read")
val nothingSent   = taskKey[Unit]("checks that the registry that asks for a certificate got no request")

def subject(part: String): String = Scenario.subject(part)

schemaRegistryUrls       := Seq(Tls.strict.url)
schemaRegistrySubjects   := Seq(RegistrySubject.latest(subject("order")))
schemaRegistryProperties := Tls.trust

seed := Def.uncached {
  Scenario.register(subject("order"), "AVRO", Scenario.record("Order"))
}

trustByJvm := Def.uncached {
  Tls.trustByJvm()
}

identifyByJvm := Def.uncached {
  Tls.identifyByJvm()
}

answered := Def.uncached {
  Scenario.expect("the registry was read", Tls.strict.requests.nonEmpty, true)
  Tls.strict.reset()
}

nothingSent := Def.uncached {
  Scenario.expect("requests without a certificate", Tls.strict.requests, Seq.empty)
}

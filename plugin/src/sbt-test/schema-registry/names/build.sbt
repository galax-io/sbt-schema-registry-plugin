val seed         = taskKey[Unit]("registers subjects whose names hold characters that Windows refuses")
val written      = taskKey[Unit]("checks that each name has a file of its own, written with %XX")
val nothingAsked = taskKey[Unit]("checks that the registry got no request")

def subject(part: String): String = Scenario.subject(part)

def inContext: String = s":.ctx:${subject("c")}"

schemaRegistryUrls     := Seq(Scenario.proxy.url)
schemaRegistrySubjects := Seq(
  RegistrySubject.pinned(subject("a:b"), 1),
  RegistrySubject.pinned(subject("a%3Ab"), 1),
  RegistrySubject.pinned(inContext, 1),
)

seed := Def.uncached {
  Seq(subject("a:b"), subject("a%3Ab"), inContext).foreach(Scenario.register(_, "AVRO", Scenario.record("Order")))
}

written := Def.uncached {
  Scenario.expect(
    "files",
    Scenario.files(schemaRegistryTargetFolder.value),
    Seq(s"${subject("a%3Ab")}-1.avsc", s"${subject("a%253Ab")}-1.avsc", s"%3A.ctx%3A${subject("c")}-1.avsc").sorted,
  )
  Scenario.expect("schema requests", Scenario.schemaRequests, 3)
  Scenario.proxy.reset()
}

nothingAsked := Def.uncached {
  Scenario.expect("requests", Scenario.proxy.requests, Seq.empty)
}

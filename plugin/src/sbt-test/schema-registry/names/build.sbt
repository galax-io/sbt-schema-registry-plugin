val seed         = taskKey[Unit]("registers subjects whose names hold characters that Windows refuses")
val written      = taskKey[Unit]("checks that each name has a file of its own, written with %xXX")
val nothingAsked = taskKey[Unit]("checks that the registry got no request")

def subject(part: String): String = Scenario.subject(part)

def inContext: String = s":.ctx:${subject("c")}"

schemaRegistryUrls     := Seq(Scenario.proxy.url)
schemaRegistrySubjects := Seq(
  RegistrySubject.pinned(subject("a:b"), 1),
  RegistrySubject.pinned(subject("a%x3Ab"), 1),
  RegistrySubject.pinned(inContext, 1),
)

def records = Seq(
  s"${subject("a%x3Ab")}-1.avsc"        -> "Colon",
  s"${subject("a%x25x3Ab")}-1.avsc"     -> "Encoded",
  s"%x3A.ctx%x3A${subject("c")}-1.avsc" -> "InContext",
)

seed := Def.uncached {
  Seq(subject("a:b") -> "Colon", subject("a%x3Ab") -> "Encoded", inContext -> "InContext").foreach { (name, record) =>
    Scenario.register(name, "AVRO", Scenario.record(record))
  }
}

written := Def.uncached {
  val folder = schemaRegistryTargetFolder.value
  Scenario.expect("files", Scenario.files(folder), records.map(_._1).sorted)
  records.foreach { (name, record) =>
    Scenario.expect(s"the schema in $name", IO.read(folder / name).contains(s"\"name\":\"$record\""), true)
  }
  Scenario.expect("schema requests", Scenario.schemaRequests, 3)
  Scenario.proxy.reset()
}

nothingAsked := Def.uncached {
  Scenario.expect("requests", Scenario.proxy.requests, Seq.empty)
}

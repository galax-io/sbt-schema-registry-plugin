val seed  = taskKey[Unit]("registers a subject")
val check = taskKey[Unit]("checks that the schema came through the second address")
val clear = taskKey[Unit]("removes the downloaded files")
val asked = taskKey[Unit]("checks that the silent address was tried")

def subject(part: String): String = Scenario.subject(part)

schemaRegistryUrls     := Seq("http://127.0.0.1:1", Scenario.proxy.url)
schemaRegistrySubjects := Seq(RegistrySubject.pinned(subject("order"), 1))

seed := Def.uncached {
  Scenario.register(subject("order"), "AVRO", Scenario.record("Order"))
}

clear := Def.uncached {
  Scenario.spare.mute()
  IO.delete(schemaRegistryTargetFolder.value)
}

asked := Def.uncached {
  Scenario.expect("the silent address was asked", Scenario.spare.requests.nonEmpty, true)
}

check := Def.uncached {
  Scenario.expect("files", Scenario.files(schemaRegistryTargetFolder.value), Seq(s"${subject("order")}-1.avsc"))
}

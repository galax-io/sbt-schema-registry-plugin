val seed     = taskKey[Unit]("registers a pinned root with one reference")
val down     = taskKey[Unit]("makes the registry answer nothing")
val up       = taskKey[Unit]("brings the registry back")
val unreachable = taskKey[Unit]("checks that both tasks succeed with the registry down and ask it nothing")
val damage   = taskKey[Unit]("changes one schema file and removes the other")
val restored = taskKey[Unit]("checks that the download put both files back")

def subject(part: String): String = Scenario.subject(part)

val expected = Def.setting(Seq("leaf", "root").map(part => schemaRegistryTargetFolder.value / s"${subject(part)}-1.avsc"))

schemaRegistryUrls     := Seq(Scenario.proxy.url)
schemaRegistrySubjects := Seq(RegistrySubject.pinned(subject("root"), 1))

seed := Def.uncached {
  Scenario.register(subject("leaf"), "AVRO", Scenario.record("Leaf"))
  Scenario.register(subject("root"), "AVRO", Scenario.record("Root", "Leaf"), Ref("it.Leaf", subject("leaf")))
}

down := Def.uncached {
  Scenario.proxy.reset()
  Scenario.proxy.cut()
}

up := Def.uncached {
  Scenario.proxy.reset()
  Scenario.proxy.restore()
}

unreachable := Def.uncached {
  val files = schemaRegistrySchemaFiles.value
  Scenario.expect("files", files.sortBy(_.getName), expected.value)
  Scenario.expect("requests", Scenario.proxy.requests, Seq.empty)
}

damage := Def.uncached {
  IO.write(expected.value.last, "edited")
  IO.delete(expected.value.head)
}

restored := Def.uncached {
  Scenario.expect("leaf", IO.read(expected.value.head).contains("Leaf"), true)
  Scenario.expect("root", IO.read(expected.value.last).contains("Root"), true)
  Scenario.expect("schema requests", Scenario.schemaRequests, 2)
}

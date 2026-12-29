val seed      = taskKey[Unit]("registers a subject")
val newGraph  = taskKey[Unit]("registers a new version that refers to another subject, which the registry fails to answer for")
val untouched = taskKey[Unit]("checks that the failed download left the folder as it was")

def subject(part: String): String = Scenario.subject(part)

def snapshot(folder: File): String =
  Option(folder.listFiles()).toSeq.flatten.sortBy(_.getName).map(file => s"${file.getName}\n${IO.read(file)}").mkString("\n")

schemaRegistryUrls     := Seq(Scenario.proxy.url)
schemaRegistrySubjects := Seq(RegistrySubject.latest(subject("order")))

seed := Def.uncached {
  Scenario.register(subject("order"), "AVRO", Scenario.record("Order"))
}

newGraph := Def.uncached {
  Scenario.expect("files before the failure", Scenario.files(schemaRegistryTargetFolder.value), Seq(s"${subject("order")}-1.avsc"))
  IO.write(baseDirectory.value / "before.txt", snapshot(schemaRegistryTargetFolder.value))
  Scenario.register(subject("item"), "AVRO", Scenario.record("Item"))
  Scenario.register(
    subject("order"),
    "AVRO",
    """{"type":"record","name":"Order","namespace":"it","fields":[{"name":"value","type":"string"},{"name":"item","type":["null","it.Item"],"default":null}]}""",
    Ref("it.Item", subject("item")),
  )
  Scenario.proxy.fail(s"/subjects/${subject("item")}/.*", 500)
}

untouched := Def.uncached {
  Scenario.expect("the folder", snapshot(schemaRegistryTargetFolder.value), IO.read(baseDirectory.value / "before.txt"))
}

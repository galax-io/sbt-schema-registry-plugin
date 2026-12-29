val seed      = taskKey[Unit]("registers a subject")
val newGraph  = taskKey[Unit]("registers a new version that refers to another subject, which the registry fails to answer for")
val untouched = taskKey[Unit]("checks that the failed download left the folder as it was")
val flaky     = taskKey[Unit]("makes the registry fail once for the referred subject")
val retried   = taskKey[Unit]("checks that the failed read was tried again and succeeded")
val missing   = taskKey[Unit]("forgets the requests before a version that does not exist is asked for")
val askedOnce = taskKey[Unit]("checks that a permanent failure was not tried again")
val once      = taskKey[Unit]("makes every request fail with a passing error and forgets the earlier ones")
val mute      = taskKey[Unit]("makes the registry never answer and starts a clock")
val quick     = taskKey[Unit]("checks that the download gave up about when its deadline passed")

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

flaky := Def.uncached {
  Scenario.proxy.reset()
  Scenario.proxy.fail(s"/subjects/${subject("item")}/.*", 503, times = 1)
}

retried := Def.uncached {
  Scenario.expect("requests for the referred subject", Scenario.proxy.requests.count(_.contains("-item/")), 2)
  Scenario.expect("files", Scenario.files(schemaRegistryTargetFolder.value).size, 3)
}

missing := Def.uncached {
  Scenario.proxy.restore()
  Scenario.proxy.reset()
}

askedOnce := Def.uncached {
  Scenario.expect("requests", Scenario.proxy.requests.size, 1)
}

once := Def.uncached {
  Scenario.proxy.reset()
  Scenario.proxy.fail(".*", 503)
}

mute := Def.uncached {
  Scenario.proxy.mute()
  IO.write(baseDirectory.value / "started.txt", System.nanoTime.toString)
}

quick := Def.uncached {
  val seconds = (System.nanoTime - IO.read(baseDirectory.value / "started.txt").toLong) / 1000000000L
  Scenario.expect(s"gave up after $seconds s, under 20", seconds < 20, true)
}

val seed     = taskKey[Unit]("registers twenty subjects")
val remember = taskKey[Unit]("keeps the list of files and removes the folder")
val same     = taskKey[Unit]("checks that the files are the same as before")
val slow     = taskKey[Unit]("makes every request take a while and forgets the earlier ones")
val oneByOne = taskKey[Unit]("checks that no two requests ran at once")
val together = taskKey[Unit]("checks that requests ran at once, never more than the parallelism")

def subject(part: String): String = Scenario.subject(part)

schemaRegistryUrls        := Seq(Scenario.proxy.url)
schemaRegistrySubjects    := Seq(RegistrySubject.matching(subject("item-.*")))
schemaRegistryParallelism := 1

seed := Def.uncached {
  (1 to 20).foreach(index => Scenario.register(subject(s"item-$index"), "AVRO", Scenario.record(s"Item$index")))
}

slow := Def.uncached {
  Scenario.proxy.reset()
  Scenario.proxy.delay(100)
}

oneByOne := Def.uncached {
  Scenario.expect("requests at once", Scenario.proxy.mostAtOnce, 1)
}

together := Def.uncached {
  val most = Scenario.proxy.mostAtOnce
  Scenario.expect(s"$most requests at once, more than one and at most 8", most > 1 && most <= 8, true)
}

remember := Def.uncached {
  IO.write(baseDirectory.value / "files.txt", Scenario.files(schemaRegistryTargetFolder.value).mkString("\n"))
  IO.delete(schemaRegistryTargetFolder.value)
}

same := Def.uncached {
  val files = Scenario.files(schemaRegistryTargetFolder.value)
  Scenario.expect("number of files", files.size, 20)
  Scenario.expect("files", files.mkString("\n"), IO.read(baseDirectory.value / "files.txt"))
}

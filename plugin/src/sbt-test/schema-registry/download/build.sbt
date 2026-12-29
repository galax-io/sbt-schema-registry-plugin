val seed  = taskKey[Unit]("registers a root with two references and a graph of 100 schemas")
val check = taskKey[Unit]("checks the files and the requests of the last download")

val size = 100

def node(index: Int): String = Scenario.subject(s"node-$index")

lazy val small = project.settings(
  schemaRegistryUrls     := Seq(Scenario.proxy.url),
  schemaRegistrySubjects := Seq(RegistrySubject.pinned(Scenario.subject("root"), 1)),
  check                  := Def.uncached {
    Scenario.expect(
      "files",
      Scenario.files(schemaRegistryTargetFolder.value),
      Seq("left", "right", "root").map(name => s"${Scenario.subject(name)}-1.avsc").sorted,
    )
    Scenario.expect("schema requests", Scenario.schemaRequests, 3)
    Scenario.proxy.reset()
  },
)

lazy val big = project.settings(
  schemaRegistryUrls     := Seq(Scenario.proxy.url),
  schemaRegistrySubjects := Seq(RegistrySubject.pinned(node(0), 1)),
  check                  := Def.uncached {
    Scenario.expect("files", Scenario.files(schemaRegistryTargetFolder.value).size, size)
    Scenario.expect("schema requests", Scenario.schemaRequests, size)
    Scenario.proxy.reset()
  },
)

lazy val root = (project in file(".")).settings(
  seed := Def.uncached {
    Seq("left", "right").foreach(name => Scenario.register(Scenario.subject(name), "AVRO", Scenario.record(name.capitalize)))
    Scenario.register(
      Scenario.subject("root"),
      "AVRO",
      Scenario.record("Root", "Left", "Right"),
      Ref("it.Left", Scenario.subject("left")),
      Ref("it.Right", Scenario.subject("right")),
    )
    (size - 1 to 0 by -1).foreach { index =>
      val used = Seq(index + 1, index + 2).filter(_ < size)
      Scenario.register(
        node(index),
        "AVRO",
        Scenario.record(s"Node$index", used.map(i => s"Node$i")*),
        used.map(i => Ref(s"it.Node$i", node(i)))*,
      )
    }
  },
)

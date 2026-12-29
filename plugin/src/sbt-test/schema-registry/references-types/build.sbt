val seed  = taskKey[Unit]("registers a chain A -> B -> C of every schema type, each import used")
val check = taskKey[Unit]("checks that the whole chain of every type was downloaded")

def subject(part: String): String = Scenario.subject(part)

schemaRegistryUrls     := Seq(Scenario.proxy.url)
schemaRegistrySubjects := Seq("avro-a", "proto-a", "json-a").map(part => RegistrySubject.pinned(subject(part), 1))

seed := Def.uncached {
  Scenario.register(subject("avro-c"), "AVRO", Scenario.record("C"))
  Scenario.register(subject("avro-b"), "AVRO", Scenario.record("B", "C"), Ref("it.C", subject("avro-c")))
  Scenario.register(subject("avro-a"), "AVRO", Scenario.record("A", "B"), Ref("it.B", subject("avro-b")))

  val proto = "syntax = \"proto3\";\npackage it;\n"
  Scenario.register(subject("proto-c"), "PROTOBUF", proto + "message C { string value = 1; }\n")
  Scenario.register(
    subject("proto-b"),
    "PROTOBUF",
    proto + "import \"c.proto\";\nmessage B { C c = 1; }\n",
    Ref("c.proto", subject("proto-c")),
  )
  Scenario.register(
    subject("proto-a"),
    "PROTOBUF",
    proto + "import \"b.proto\";\nmessage A { B b = 1; }\n",
    Ref("b.proto", subject("proto-b")),
  )

  Scenario.register(subject("json-c"), "JSON", """{"type":"object","properties":{"value":{"type":"string"}}}""")
  Scenario.register(
    subject("json-b"),
    "JSON",
    """{"type":"object","properties":{"c":{"$ref":"c.json"}}}""",
    Ref("c.json", subject("json-c")),
  )
  Scenario.register(
    subject("json-a"),
    "JSON",
    """{"type":"object","properties":{"b":{"$ref":"b.json"}}}""",
    Ref("b.json", subject("json-b")),
  )
}

check := Def.uncached {
  Scenario.expect(
    "files",
    Scenario.files(schemaRegistryTargetFolder.value),
    Seq("avro" -> "avsc", "proto" -> "proto", "json" -> "json").flatMap { (kind, extension) =>
      Seq("a", "b", "c").map(link => s"${subject(s"$kind-$link")}-1.$extension")
    }.sorted,
  )
  Scenario.expect("schema requests", Scenario.schemaRequests, 9)
}

val seed    = taskKey[Unit]("registers a subject and makes the registry ask for a password")
val check   = taskKey[Unit]("checks the downloaded file")
val refused = taskKey[Unit]("checks that the download fails and that no message holds a password")

def subject(part: String): String = Scenario.subject(part)

schemaRegistryUrls     := Seq(Scenario.proxy.url)
schemaRegistrySubjects := Seq(RegistrySubject.latest(subject("order")))
schemaRegistryAuth     := Some(SchemaRegistryAuth.BasicAuth("reader", "hunter2"))

seed := Def.uncached {
  Scenario.register(subject("order"), "AVRO", Scenario.record("Order"))
  val credentials = java.util.Base64.getEncoder.encodeToString("reader:hunter2".getBytes("UTF-8"))
  Scenario.proxy.requireAuthorization(s"Basic $credentials")
}

check := Def.uncached {
  Scenario.expect("files", Scenario.files(schemaRegistryTargetFolder.value), Seq(s"${subject("order")}-1.avsc"))
}

refused := Def.uncached {
  val messages = schemaRegistryDownload.result.value match {
    case Result.Inc(incomplete) => Incomplete.allExceptions(incomplete).map(_.getMessage).mkString("\n")
    case Result.Value(_)        => sys.error("the download succeeded")
  }
  Scenario.expect("a password in a message", messages.contains("hunter"), false)
}

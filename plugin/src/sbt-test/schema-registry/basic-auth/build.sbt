val seed    = taskKey[Unit]("registers a subject and makes the registry ask for a password")
val check   = taskKey[Unit]("checks the downloaded file")
val refused = taskKey[Unit]("checks that the download fails and that no message holds a password")

val askPunctuated = taskKey[Unit]("makes the registry ask for a password with spaces and punctuation")
val askEmpty      = taskKey[Unit]("makes the registry ask for an empty password")
val askAgain      = taskKey[Unit]("makes the registry ask for the first password")
val registered    = taskKey[Unit]("checks that the schema was registered")
val unregistered  = taskKey[Unit]("checks that the registration fails and that no message holds a password")
val unchecked     = taskKey[Unit]("checks that the compatibility check fails and that no message holds a password")

def ask(password: String): Unit = {
  val credentials = java.util.Base64.getEncoder.encodeToString(s"reader:$password".getBytes("UTF-8"))
  Scenario.proxy.requireAuthorization(s"Basic $credentials")
}

def subject(part: String): String = Scenario.subject(part)

schemaRegistryUrls     := Seq(Scenario.proxy.url)
schemaRegistrySubjects := Seq(RegistrySubject.latest(subject("order")))
schemaRegistryAuth     := Some(SchemaRegistryAuth.BasicAuth("reader", "hunter2"))

schemaRegistryRegistrations := Seq(SchemaRegistration(subject("note"), baseDirectory.value / "note.avsc"))

seed := Def.uncached {
  Scenario.register(subject("order"), "AVRO", Scenario.record("Order"))
  ask("hunter2")
}

askPunctuated := Def.uncached {
  ask("p@ss word:;#?&%")
}

askEmpty := Def.uncached {
  ask("")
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

askAgain := Def.uncached {
  ask("hunter2")
}

registered := Def.uncached {
  Scenario.expect("versions of note", Scenario.versions(subject("note")), "[1]")
}

unregistered := Def.uncached {
  val messages = schemaRegistryRegister.result.value match {
    case Result.Inc(incomplete) => Incomplete.allExceptions(incomplete).map(_.getMessage).mkString("\n")
    case Result.Value(_)        => sys.error("the registration succeeded")
  }
  Scenario.expect("a password in a message", messages.contains("hunter"), false)
  Scenario.expect(s"a refusal in $messages", messages.contains("Unauthorized"), true)
  Scenario.expect(s"the subject in $messages", messages.contains(subject("note")), true)
}

unchecked := Def.uncached {
  val messages = schemaRegistryTestCompatibility.result.value match {
    case Result.Inc(incomplete) => Incomplete.allExceptions(incomplete).map(_.getMessage).mkString("\n")
    case Result.Value(_)        => sys.error("the check succeeded")
  }
  Scenario.expect("a password in a message", messages.contains("hunter"), false)
  Scenario.expect(s"a refusal in $messages", messages.contains("Unauthorized"), true)
  Scenario.expect(s"the subject in $messages", messages.contains(subject("note")), true)
}

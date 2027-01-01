val seed       = taskKey[Unit]("registers subjects in a context and one of a like name outside it")
val inside     = taskKey[Unit]("checks the files of a download by pattern inside the context")
val dotless    = taskKey[Unit]("checks the files of the same download when the address has no dot")
val listed     = taskKey[Unit]("checks the listing inside the context")
val registered = taskKey[Unit]("checks that the registration went to the context")
val incompatible = taskKey[Unit]("changes the schema of order so that its old version cannot be read")
val outside    = taskKey[Unit]("checks the listing and the files without a context")
val refusedAsIncompatible = taskKey[Unit]("checks that the check fails for the changed schema")

val context = s".${Scenario.prefix}"

def subject(part: String): String = Scenario.subject(part)

def within(part: String): String = s":$context:${subject(part)}"

/** The lines that the last listing logged, without the level and the time of the log. */
def logged(file: File): Seq[String] =
  IO.readLines(file)
    .map(_.replaceAll("\u001b\\[[0-9;]*m", "").replaceAll("^.*?\\[(info|warn)\\] ", ""))
    .filter(_.contains("(versions:"))
    .map(_.trim.takeWhile(_ != ' '))

def downloaded(folder: File, parts: String*): Unit =
  Scenario.expect(s"files of $folder", Scenario.files(folder), parts.map(part => s"${subject(part)}-1.avsc").sorted)

schemaRegistryUrls          := Seq(s"${Scenario.proxy.url}/contexts/$context")
schemaRegistrySubjects      := Seq(RegistrySubject.matching(subject("users-.*")))
schemaRegistrySubjectFilter := Some(Scenario.prefix)

seed := Def.uncached {
  Scenario.register(within("users-a"), "AVRO", Scenario.record("A"))
  Scenario.register(within("money"), "AVRO", Scenario.record("Money"))
  Scenario.register(within("users-b"), "AVRO", Scenario.record("B", "Money"), Ref("it.Money", subject("money")))
  Scenario.register(subject("users-root"), "AVRO", Scenario.record("Root"))
}

inside := Def.uncached {
  downloaded(schemaRegistryTargetFolder.value, "money", "users-a", "users-b")
}

dotless := Def.uncached {
  downloaded(baseDirectory.value / "dotless", "money", "users-a", "users-b")
}

listed := Def.uncached {
  Scenario.expect(
    "names",
    logged((Compile / schemaRegistryListSubjects / streams).value.cacheDirectory / "out"),
    Seq("money", "users-a", "users-b").map(subject),
  )
}

registered := Def.uncached {
  Seq("order", "line").foreach { part =>
    Scenario.expect(s"versions of $part in the context", Scenario.versions(within(part)), "[1]")
    Scenario.expect(s"no $part outside it", Scenario.versions(subject(part)).contains("40401"), true)
  }
}

incompatible := Def.uncached {
  IO.write(
    baseDirectory.value / "schemas" / "order.avsc",
    """{"type":"record","name":"Order","namespace":"it","fields":[{"name":"line","type":"it.Line"},{"name":"total","type":"long"}]}""",
  )
}

outside := Def.uncached {
  val names = logged((Compile / schemaRegistryListSubjects / streams).value.cacheDirectory / "out")
  Scenario.expect("the full name of a context subject", names.contains(within("users-a")), true)
  Scenario.expect("the plain name outside a context", names.contains(subject("users-root")), true)
  downloaded(baseDirectory.value / "outside", "users-root")
}

refusedAsIncompatible := Def.uncached {
  val reason = schemaRegistryTestCompatibility.result.value match {
    case Result.Inc(incomplete) => Incomplete.allExceptions(incomplete).map(_.getMessage).mkString("\n")
    case Result.Value(_)        => sys.error("the check succeeded")
  }
  Scenario.expect(s"the reason in $reason", reason.contains(subject("order")) && reason.contains("incompatible"), true)
}

val seed      = taskKey[Unit]("registers three subjects, one with two versions and a level")
val listedAll = taskKey[Unit]("checks the listing of all three")
val listedOne = taskKey[Unit]("checks the listing of the one the filter names")
val unreadable = taskKey[Unit]("checks the listing when levels cannot be read")
val deny      = taskKey[Unit]("makes the registry refuse to tell a level")
val restore   = taskKey[Unit]("ends the refusals")
val slow      = taskKey[Unit]("holds every request for a while")
val atMostTwo = taskKey[Unit]("checks how many requests were made at once")
val noWorkers   = taskKey[Unit]("checks that a parallelism of zero is refused")
val unreachable = taskKey[Unit]("checks that a registry that does not answer fails the listing")

def subject(part: String): String = Scenario.subject(part)

def refusal(outcome: Result[Unit]): String =
  outcome match {
    case Result.Inc(incomplete) => Incomplete.allExceptions(incomplete).map(_.getMessage).mkString("\n")
    case Result.Value(_)        => sys.error("the listing succeeded")
  }

/** The lines that the last listing logged, without the level and the time of the log. */
def logged(file: File): Seq[String] =
  IO.readLines(file).map(_.replaceAll("\u001b\\[[0-9;]*m", "").replaceAll("^.*?\\[(info|warn)\\] ", ""))

schemaRegistryUrls          := Seq(Scenario.proxy.url)
schemaRegistrySubjectFilter := Some(Scenario.prefix)

seed := Def.uncached {
  Scenario.register(subject("orders"), "AVRO", Scenario.record("Order"))
  Scenario.compatibility(subject("orders"), "NONE")
  Scenario.register(subject("orders"), "AVRO", Scenario.record("Changed"))
  Scenario.register(subject("payments"), "AVRO", Scenario.record("Payment"))
  Scenario.register(subject("users"), "AVRO", Scenario.record("User"))
  Scenario.proxy.reset()
}

listedAll := Def.uncached {
  val lines = logged((Compile / schemaRegistryListSubjects / streams).value.cacheDirectory / "out")
  val width = subject("payments").length
  Scenario.expect(
    "the listing",
    lines.filter(line => line.contains(Scenario.prefix) || line.startsWith("Found")),
    Seq(
      "Found 3 subject(s):",
      s"  ${subject("orders").padTo(width, ' ')}  (versions: 1..2, compat: NONE)",
      s"  ${subject("payments")}  (versions: 1, compat: (default))",
      s"  ${subject("users").padTo(width, ' ')}  (versions: 1, compat: (default))",
    ),
  )
  Scenario.expect("requests", Scenario.proxy.requests.size, 1 + 2 * 3)
  Scenario.proxy.reset()
}

listedOne := Def.uncached {
  val lines = logged((Compile / schemaRegistryListSubjects / streams).value.cacheDirectory / "out")
  Scenario.expect("the listing", lines.filter(_.contains("(versions:")), Seq(s"  ${subject("users")}  (versions: 1, compat: (default))"))
  Scenario.expect("requests", Scenario.proxy.requests.size, 1 + 2)
  Scenario.proxy.reset()
}

deny := Def.uncached {
  Scenario.proxy.fail("/config/.*", 403)
}

unreadable := Def.uncached {
  val lines = logged((Compile / schemaRegistryListSubjects / streams).value.cacheDirectory / "out")
  val told  = lines.filter(_.contains("(versions:"))
  Scenario.expect("levels", told.size == 3 && told.forall(_.endsWith("compat: (unknown))")), true)
  Scenario.expect("a warning", lines.exists(_.contains("level of 3 subject(s) could not be read")), true)
}

restore := Def.uncached {
  Scenario.proxy.restore()
}

slow := Def.uncached {
  Scenario.proxy.reset()
  Scenario.proxy.delay(200)
}

atMostTwo := Def.uncached {
  Scenario.expect("requests at once", Scenario.proxy.mostAtOnce, 2)
  Scenario.proxy.delay(0)
}

noWorkers := Def.uncached {
  Scenario.expect("the reason", refusal(schemaRegistryListSubjects.result.value).contains("schemaRegistryParallelism"), true)
}

unreachable := Def.uncached {
  Scenario.expect("the reason", refusal(schemaRegistryListSubjects.result.value).contains("listing the subjects failed"), true)
}

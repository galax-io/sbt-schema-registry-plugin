val seed       = taskKey[Unit]("registers a subject and forgets the requests")
val levels     = taskKey[Unit]("checks that both levels are set and logged")
val inContext  = taskKey[Unit]("checks that the level of the context is set and the global one is left")
val inOrder    = taskKey[Unit]("checks that the global level is written first")
val untouched  = taskKey[Unit]("checks that a registration set no level")
val idle       = taskKey[Unit]("checks that nothing was asked and that it was said")
val deny       = taskKey[Unit]("makes the registry refuse one subject")
val denied     = taskKey[Unit]("checks that the other level is set and the refused one is named")
val lose       = taskKey[Unit]("loses the answer to the next write of a level")
val once       = taskKey[Unit]("checks that the level was written once")
val misnamed   = taskKey[Unit]("checks that a name that is none is refused before any request")
val forget     = taskKey[Unit]("forgets the requests")

val context = s".${Scenario.prefix}"

def subject(part: String): String = Scenario.subject(part)

def set(level: String): String = s"""{"compatibilityLevel":"$level"}"""

/** The lines that the last run logged, without the level and the time of the log. */
def logged(file: File): Seq[String] =
  IO.readLines(file).map(_.replaceAll("\u001b\\[[0-9;]*m", "").replaceAll("^.*?\\[(info|warn)\\] ", ""))

def told(result: Result[Unit]): String = {
  def all(failure: Incomplete): Seq[String] =
    failure.message.toSeq ++ failure.directCause.map(_.getMessage) ++ failure.causes.flatMap(all)

  result match {
    case Result.Inc(failure) => all(failure).mkString("\n")
    case Result.Value(_)     => sys.error("the task did not fail")
  }
}

schemaRegistryUrls          := Seq(Scenario.proxy.url)
schemaRegistryCompatibility := Map(
  subject("orders") -> CompatibilityLevel.Full,
  subject("new")    -> CompatibilityLevel.ForwardTransitive,
)

seed := Def.uncached {
  Scenario.register(subject("orders"), "AVRO", Scenario.record("Order"))
  Scenario.proxy.reset()
}

levels := Def.uncached {
  Scenario.expect("the level of orders", Scenario.level(subject("orders")), set("FULL"))
  Scenario.expect("the level of the subject to come", Scenario.level(subject("new")), set("FORWARD_TRANSITIVE"))
  Scenario.expect("requests", Scenario.proxy.requests, Seq("new", "orders").map(part => s"/config/${subject(part)}"))
  Scenario.expect(
    "a line for each",
    logged((Compile / schemaRegistrySetCompatibility / streams).value.cacheDirectory / "out")
      .filter(_.contains("compatibility level")),
    Seq(
      s"${subject("new")}: compatibility level set to FORWARD_TRANSITIVE",
      s"${subject("orders")}: compatibility level set to FULL",
    ),
  )
  Scenario.proxy.reset()
}

inContext := Def.uncached {
  Scenario.expect("the level of the context", Scenario.globalLevel(Some(context)), set("FORWARD"))
  Scenario.expect("the global level", Scenario.globalLevel(), set("BACKWARD"))
  Scenario.expect("requests", Scenario.proxy.requests, Seq(s"/contexts/$context/config"))
  Scenario.proxy.reset()
}

inOrder := Def.uncached {
  Scenario.expect(
    "requests",
    Scenario.proxy.requests,
    "/config" +: Seq("new", "orders").map(part => s"/config/${subject(part)}"),
  )
  Scenario.proxy.reset()
}

untouched := Def.uncached {
  Scenario.expect("versions", Scenario.versions(subject("orders")), "[1,2]")
  Scenario.expect("requests for a level", Scenario.proxy.requests.filter(_.startsWith("/config")), Seq.empty[String])
  Scenario.expect("the level of orders", Scenario.level(subject("orders")), set("FULL"))
  Scenario.proxy.reset()
}

idle := Def.uncached {
  val lines = logged((Compile / schemaRegistrySetCompatibility / streams).value.cacheDirectory / "out")
  Scenario.expect("a warning", lines.exists(_.contains("no compatibility level is set")), true)
  Scenario.expect("requests", Scenario.proxy.requests, Seq.empty[String])
}

forget := Def.uncached {
  Scenario.proxy.reset()
}

deny := Def.uncached {
  Scenario.proxy.reset()
  Scenario.proxy.fail(s"/config/${subject("bad")}", 403)
}

denied := Def.uncached {
  val message = told(schemaRegistrySetCompatibility.result.value)
  Scenario.expect(s"the refused subject in $message", message.contains(s"${subject("bad")}: "), true)
  Scenario.expect("the other level", Scenario.level(subject("good")), set("FULL"))
  Scenario.proxy.restore()
}

lose := Def.uncached {
  Scenario.proxy.reset()
  Scenario.proxy.loseAnswer(s"/config/${subject("lost")}", 1)
}

once := Def.uncached {
  Scenario.expect("the level", Scenario.level(subject("lost")), set("FULL"))
  Scenario.expect("requests", Scenario.proxy.methods, Seq("PUT", "GET"))
  Scenario.proxy.restore()
  Scenario.proxy.reset()
}

misnamed := Def.uncached {
  val message = told(schemaRegistrySetCompatibility.result.value)
  Scenario.expect(s"the name in $message", message.contains("not a subject name: 'a/b'"), true)
  Scenario.expect("requests", Scenario.proxy.requests, Seq.empty[String])
}

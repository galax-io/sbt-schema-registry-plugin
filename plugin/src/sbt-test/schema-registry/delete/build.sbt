val seed        = taskKey[Unit]("registers the subjects anew and forgets the requests")
val softDeleted = taskKey[Unit]("checks that the subject is soft-deleted and that the log names its versions")
val already     = taskKey[Unit]("checks what a second soft deletion says")
val gone        = taskKey[Unit]("checks that nothing is left of the subject")
val stillThere  = taskKey[Unit]("checks that a live subject is not deleted for good")
val versionSoft = taskKey[Unit]("checks that only the second version is soft-deleted")
val versionGone = taskKey[Unit]("checks that only the first version is left")
val referenced  = taskKey[Unit]("checks that a referred schema is left")
val forget      = taskKey[Unit]("forgets the requests")
val unasked     = taskKey[Unit]("checks that wrong arguments asked nothing")
val once        = taskKey[Unit]("checks that one deletion was asked for")
val lose        = taskKey[Unit]("loses the answer to the next deletion")
val askedOnce   = taskKey[Unit]("checks that the registry was asked instead of deleting again")

val subject = "scripted-delete"
val money   = "scripted-delete-money"
val wallet  = "scripted-delete-wallet"

def told(result: Result[Unit]): String = {
  def all(failure: Incomplete): Seq[String] =
    failure.message.toSeq ++ failure.directCause.map(_.getMessage) ++ failure.causes.flatMap(all)

  result match {
    case Result.Inc(failure) => all(failure).mkString("\n")
    case Result.Value(_)     => sys.error("the task did not fail")
  }
}

def says(message: String, part: String): Unit =
  Scenario.expect(s"'$part' in: $message", message.contains(part), true)

/** The lines that the last run logged, without the level and the time of the log. */
def logged(file: File): Seq[String] =
  IO.readLines(file).map(_.replaceAll("\u001b\\[[0-9;]*m", "").replaceAll("^.*?\\[(info|warn)\\] ", ""))

def throughProxy: Def.Setting[Seq[String]] = schemaRegistryUrls := Seq(Scenario.proxy.url)

lazy val other = project.settings(throughProxy)

lazy val root = (project in file("."))
  .aggregate(other)
  .settings(
    throughProxy,
    seed := Def.uncached {
      Scenario.remove(subject)
      Scenario.register(subject, "AVRO", Scenario.record("Order"))
      Scenario.compatibility(subject, "NONE")
      Scenario.register(subject, "AVRO", Scenario.record("Changed"))
      Scenario.register(money, "AVRO", Scenario.record("Money"))
      Scenario.register(wallet, "AVRO", Scenario.record("Wallet", "Money"), Ref("it.Money", money))
      Scenario.proxy.reset()
    },
    softDeleted := Def.uncached {
      Scenario.expect("live versions", Scenario.versions(subject).contains("40401"), true)
      Scenario.expect("all versions", Scenario.allVersions(subject), "[1,2]")
      Scenario.expect(
        "the log",
        logged((Compile / schemaRegistryDelete / streams).value.cacheDirectory / "out").filter(_.startsWith(subject)),
        Seq(s"$subject: soft-deleted versions 1, 2"),
      )
    },
    already := Def.uncached {
      says(told((Compile / schemaRegistryDelete).toTask(s" $subject").result.value), "add --permanent")
    },
    gone := Def.uncached {
      Scenario.expect("all versions", Scenario.allVersions(subject).contains("40401"), true)
    },
    stillThere := Def.uncached {
      says(told((Compile / schemaRegistryDelete).toTask(s" $subject --permanent").result.value), "without --permanent")
      Scenario.expect("versions", Scenario.versions(subject), "[1,2]")
    },
    versionSoft := Def.uncached {
      Scenario.expect("live versions", Scenario.versions(subject), "[1]")
      Scenario.expect("all versions", Scenario.allVersions(subject), "[1,2]")
    },
    versionGone := Def.uncached {
      Scenario.expect("all versions", Scenario.allVersions(subject), "[1]")
    },
    referenced := Def.uncached {
      says(told((Compile / schemaRegistryDelete).toTask(s" $money").result.value), "references exist")
      Scenario.expect("versions", Scenario.versions(money), "[1]")
    },
    forget := Def.uncached {
      Scenario.proxy.reset()
    },
    unasked := Def.uncached {
      says(told((Compile / schemaRegistryDelete).toTask("").result.value), "usage: schemaRegistryDelete")
      Scenario.expect("requests", Scenario.proxy.requests, Seq.empty[String])
    },
    once := Def.uncached {
      Scenario.expect("requests", Scenario.proxy.methods, Seq("GET", "DELETE"))
    },
    lose := Def.uncached {
      Scenario.proxy.reset()
      Scenario.proxy.loseAnswer(s"/subjects/$subject", 1)
    },
    askedOnce := Def.uncached {
      Scenario.expect("requests", Scenario.proxy.methods, Seq("GET", "DELETE", "GET"))
      Scenario.expect("all versions", Scenario.allVersions(subject), "[1,2]")
      Scenario.proxy.restore()
    },
  )

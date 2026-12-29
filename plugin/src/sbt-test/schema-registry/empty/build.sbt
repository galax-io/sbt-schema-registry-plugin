val nothing = taskKey[Unit]("checks that nothing was asked for and nothing written")
val warned  = taskKey[Unit]("checks that the download said why it got nothing")

val defaults = taskKey[Unit]("checks the values of a build that sets nothing")

defaults := Def.uncached {
  Scenario.expect(
    "defaults",
    Seq[Any](
      schemaRegistryUrls.value,
      schemaRegistrySubjects.value,
      schemaRegistryCleanup.value,
      schemaRegistryTimeout.value.toSeconds,
      schemaRegistryAuth.value,
      schemaRegistryProperties.value,
      schemaRegistryParallelism.value,
      schemaRegistryRetries.value,
    ),
    Seq[Any](Seq("http://localhost:8081"), Seq.empty, false, 60L, None, Map.empty, 4, 3),
  )
}

warned := Def.uncached {
  val logs = (baseDirectory.value / "target" ** "out").get().filter(_.getPath.contains("schemaRegistry"))
  Scenario.expect("a warning about the empty list", logs.exists(IO.read(_).contains("the list of subjects is empty")), true)
}

nothing := Def.uncached {
  Scenario.expect("requests", Scenario.proxy.requests, Seq.empty)
  Scenario.expect("files", Scenario.files(schemaRegistryTargetFolder.value), Seq.empty)
}

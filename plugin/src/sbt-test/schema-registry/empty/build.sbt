val nothing = taskKey[Unit]("checks that nothing was asked for and nothing written")
val warned  = taskKey[Unit]("checks that the download said why it got nothing")

schemaRegistryUrls := Seq(Scenario.proxy.url)

warned := Def.uncached {
  val logs = (baseDirectory.value / "target" ** "out").get().filter(_.getPath.contains("schemaRegistry"))
  Scenario.expect("a warning about the empty list", logs.exists(IO.read(_).contains("the list of subjects is empty")), true)
}

nothing := Def.uncached {
  Scenario.expect("requests", Scenario.proxy.requests, Seq.empty)
  Scenario.expect("files", Scenario.files(schemaRegistryTargetFolder.value), Seq.empty)
}

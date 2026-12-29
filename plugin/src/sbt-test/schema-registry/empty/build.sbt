val nothing = taskKey[Unit]("checks that nothing was asked for and nothing written")

schemaRegistryUrls := Seq(Scenario.proxy.url)

nothing := Def.uncached {
  Scenario.expect("requests", Scenario.proxy.requests, Seq.empty)
  Scenario.expect("files", Scenario.files(schemaRegistryTargetFolder.value), Seq.empty)
}

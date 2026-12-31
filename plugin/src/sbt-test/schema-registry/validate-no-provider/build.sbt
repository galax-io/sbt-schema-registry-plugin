val told     = taskKey[Unit]("checks that the missing parser of Protobuf is answered with the line that adds it")
val toldJson = taskKey[Unit]("checks that the missing parser of JSON Schema is answered with the line that adds it")

schemaRegistryRegistrations := Seq(SchemaRegistration(Scenario.subject("money"), baseDirectory.value / "schemas" / "money.proto"))

told := Def.uncached {
  val message = schemaRegistryValidate.result.value match {
    case Result.Inc(incomplete) => Incomplete.allExceptions(incomplete).map(_.getMessage).mkString("\n")
    case Result.Value(_)        => sys.error("the schema passed")
  }
  val line    = "\"io.confluent\" % \"kafka-protobuf-provider\" % \"" + sys.props("confluent.version") + "\""
  Scenario.expect(s"'$line' in $message", message.contains(line), true)
}

toldJson := Def.uncached {
  val message = schemaRegistryValidate.result.value match {
    case Result.Inc(incomplete) => Incomplete.allExceptions(incomplete).map(_.getMessage).mkString("\n")
    case Result.Value(_)        => sys.error("the schema passed")
  }
  val line    = "\"io.confluent\" % \"kafka-json-schema-provider\" % \"" + sys.props("confluent.version") + "\""
  Scenario.expect(s"'$line' in $message", message.contains(line), true)
}

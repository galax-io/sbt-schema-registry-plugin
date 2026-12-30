import sbtavrohugger.SbtAvrohugger.autoImport.*

val seed = taskKey[Unit]("registers the schemas of the main sources and of the tests")

val protobuf = "4.33.2"

def subject(part: String): String = Scenario.subject(part)

def schemas(part: String) = Seq(
  schemaRegistryUrls            := Seq(Scenario.proxy.url),
  schemaRegistrySubjects        := Seq(RegistrySubject.latest(subject(part))),
  Test / schemaRegistrySubjects := Seq(RegistrySubject.latest(subject(s"test-$part"))),
)

def proto(name: String): String = s"""syntax = "proto3";
                                     |package it;
                                     |option java_multiple_files = true;
                                     |option java_outer_classname = "${name}Schema";
                                     |message $name { string id = 1; }
                                     |""".stripMargin

ThisBuild / scalaVersion := "3.8.4"

lazy val javaAvro = (project in file("java-avro"))
  .enablePlugins(SbtAvro)
  .settings(
    schemas("invoice"),
    Compile / avroUnmanagedSourceDirectories += (Compile / schemaRegistryTargetFolder).value,
    Compile / avroGenerate := (Compile / avroGenerate).dependsOn(Compile / schemaRegistrySchemaFiles).value,
    Test / avroUnmanagedSourceDirectories += (Test / schemaRegistryTargetFolder).value,
    Test / avroGenerate := (Test / avroGenerate).dependsOn(Test / schemaRegistrySchemaFiles).value,
  )

lazy val scalaAvro = (project in file("scala-avro")).settings(
  schemas("shipment"),
  Compile / avroSourceDirectories += (Compile / schemaRegistryTargetFolder).value,
  Compile / avroScalaGenerate := (Compile / avroScalaGenerate).dependsOn(Compile / schemaRegistrySchemaFiles).value,
  Compile / sourceGenerators += (Compile / avroScalaGenerate).taskValue,
  Test / avroSourceDirectories += (Test / schemaRegistryTargetFolder).value,
  Test / avroScalaGenerate := (Test / avroScalaGenerate).dependsOn(Test / schemaRegistrySchemaFiles).value,
  Test / sourceGenerators += (Test / avroScalaGenerate).taskValue,
)

def inContext: String = s":.ctx:${subject("refund")}"

lazy val protocol = (project in file("proto")).settings(
  schemas("payment"),
  schemaRegistrySubjects += RegistrySubject.latest(inContext),
  inConfig(Test)(sbtprotoc.ProtocPlugin.protobufConfigSettings),
  Compile / PB.protoSources += (Compile / schemaRegistryTargetFolder).value,
  Compile / PB.targets := Seq(PB.gens.java(protobuf) -> (Compile / sourceManaged).value / "protobuf"),
  Compile / PB.generate := (Compile / PB.generate).dependsOn(Compile / schemaRegistrySchemaFiles).value,
  Test / PB.protoSources += (Test / schemaRegistryTargetFolder).value,
  Test / PB.targets := Seq(PB.gens.java(protobuf) -> (Test / sourceManaged).value / "protobuf"),
  Test / PB.generate := (Test / PB.generate).dependsOn(Test / schemaRegistrySchemaFiles).value,
)

seed := Def.uncached {
  Seq("Invoice" -> "invoice", "Shipment" -> "shipment").foreach { (name, part) =>
    Scenario.register(subject(part), "AVRO", Scenario.record(name))
    Scenario.register(subject(s"test-$part"), "AVRO", Scenario.record(s"Test$name"))
  }
  Scenario.register(subject("payment"), "PROTOBUF", proto("Payment"))
  Scenario.register(subject("test-payment"), "PROTOBUF", proto("TestPayment"))
  Scenario.register(
    inContext,
    "PROTOBUF",
    "syntax = \"proto3\";\npackage it;\noption java_multiple_files = true;\nmessage Refund { string id = 1; }\n",
  )
}

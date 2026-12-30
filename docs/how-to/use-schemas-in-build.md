# How to use the schemas in a build

`schemaRegistrySchemaFiles` returns the schema files and downloads the missing ones first. Make the task that needs them depend on it.

The lines below name the configuration. Write it too: `schemaRegistryTargetFolder.value` without one is the folder of `Compile`, also inside `Test / ... :=`.

## Generate code with sbt-avro

```scala
enablePlugins(SbtAvro)

Compile / avroUnmanagedSourceDirectories += (Compile / schemaRegistryTargetFolder).value
Compile / avroGenerate := (Compile / avroGenerate).dependsOn(Compile / schemaRegistrySchemaFiles).value
```

## Generate code with sbt-avrohugger

```scala
import sbtavrohugger.SbtAvrohugger.autoImport.*

Compile / avroSourceDirectories += (Compile / schemaRegistryTargetFolder).value
Compile / avroScalaGenerate := (Compile / avroScalaGenerate).dependsOn(Compile / schemaRegistrySchemaFiles).value
Compile / sourceGenerators += (Compile / avroScalaGenerate).taskValue
```

`sbt compile` on a clean project then downloads, generates and compiles.

## Generate code with sbt-protoc

```scala
Compile / PB.targets := Seq(PB.gens.java("4.33.2") -> (Compile / sourceManaged).value / "protobuf")
Compile / PB.protoSources += (Compile / schemaRegistryTargetFolder).value
Compile / PB.generate := (Compile / PB.generate).dependsOn(Compile / schemaRegistrySchemaFiles).value
```

`protoc` takes the name of the outer Java class from the file name, `<subject>-<version>.proto`. Set `option java_outer_classname` in the schema to keep that name the same from version to version, and when the subject starts with a digit. An `import` by the name of a reference does not resolve, because the file has another name.

## Give the tests their own schemas

```scala
schemaRegistrySubjects        := Seq(RegistrySubject.latest("orders-value"))
Test / schemaRegistrySubjects := Seq(RegistrySubject.latest("orders-fixture-value"))
```

The tests download into `test-schemas`. Give their code generator the same lines with `Test` in place of `Compile`. sbt-protoc also needs its settings for the tests:

```scala
inConfig(Test)(sbtprotoc.ProtocPlugin.protobufConfigSettings)
```

## Give each project its own folder

Do not let two projects write to one folder: each would see the files of the other as not its own. The default folder is already under the `target` of its project.

## Keep one version of a record

A folder with `orders-value-3.avsc` and `orders-value-4.avsc` holds the same record twice, and a code generator refuses it (`Can't redefine`). This happens with `latest` and `matching` when a new version appears, or when you change a pinned version. Let the plugin remove what it no longer needs:

```scala
schemaRegistryCleanup := true
```

It removes only files that it wrote itself and that nobody has changed since. See [files of the target folder](../reference/files.md).

## Build without the registry

A build whose subjects are all pinned asks the registry for nothing once the files are there. `latest` and `matching` always ask.

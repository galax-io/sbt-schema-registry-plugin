# How to use the schemas in a build

`schemaRegistrySchemaFiles` returns the schema files and downloads the missing ones first. Make the task that needs them depend on it.

## Generate code with sbt-avrohugger

```scala
import sbtavrohugger.SbtAvrohugger.autoImport.*

schemaRegistrySubjects := Seq(RegistrySubject.pinned("orders-value", 3))

Compile / avroSourceDirectories += schemaRegistryTargetFolder.value
Compile / avroScalaGenerate := (Compile / avroScalaGenerate).dependsOn(schemaRegistrySchemaFiles).value
Compile / sourceGenerators += (Compile / avroScalaGenerate).taskValue
```

`sbt compile` on a clean project then downloads, generates and compiles.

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

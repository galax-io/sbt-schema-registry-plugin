[![CI](https://github.com/galax-io/sbt-schema-registry-plugin/actions/workflows/ci.yml/badge.svg)](https://github.com/galax-io/sbt-schema-registry-plugin/actions/workflows/ci.yml)
[![Maven Central](https://img.shields.io/maven-central/v/org.galaxio/sbt-schema-registry-plugin_sbt2_3.svg)](https://central.sonatype.com/artifact/org.galaxio/sbt-schema-registry-plugin_sbt2_3)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)
[![Scala Steward badge](https://img.shields.io/badge/Scala_Steward-helping-blue.svg?style=flat&logo=data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAA4AAAAQCAMAAAARSr4IAAAAVFBMVEUAAACHjojlOy5NWlrKzcYRKjGFjIbp293YycuLa3pYY2LSqql4f3pCUFTgSjNodYRmcXUsPD/NTTbjRS+2jomhgnzNc223cGvZS0HaSD0XLjbaSjElhIr+AAAAAXRSTlMAQObYZgAAAHlJREFUCNdNyosOwyAIhWHAQS1Vt7a77/3fcxxdmv0xwmckutAR1nkm4ggbyEcg/wWmlGLDAA3oL50xi6fk5ffZ3E2E3QfZDCcCN2YtbEWZt+Drc6u6rlqv7Uk0LdKqqr5rk2UCRXOk0vmQKGfc94nOJyQjouF9H/wCc9gECEYfONoAAAAASUVORK5CYII=)](https://scala-steward.org)

# SBT Schema Registry Plugin

An sbt 2 plugin that downloads Avro, Protobuf and JSON Schema definitions from a Confluent Schema Registry, with everything they refer to, and publishes yours in the order of their references.

This branch is version 2, which is not released yet. The released plugin is 1.x: its [documentation](https://github.com/galax-io/sbt-schema-registry-plugin/blob/release/1.13.0/docs/README.md) and code are on the `release/1.*` branches.

## Installation

In `project/plugins.sbt`:

```scala
resolvers += "Confluent" at "https://packages.confluent.io/maven/"

addSbtPlugin("org.galaxio" % "sbt-schema-registry-plugin" % "<plugin-version>")
```

Version 2 needs sbt 2.0.0 or later and Java 17 or later.

## Quick start

In `build.sbt`:

```scala
schemaRegistryUrls     := Seq("http://localhost:8081")
schemaRegistrySubjects := Seq(
  RegistrySubject.pinned("orders-value", 3),
  RegistrySubject.latest("payments-value"),
  RegistrySubject.matching("users-.*"),
)
```

```bash
sbt schemaRegistryDownload
```

The files are written to `target/.../schemas` as `<subject>-<version>.avsc`, `.proto` or `.json`.

## Publish

```scala
schemaRegistryRegistrations := Seq(
  SchemaRegistration("orders-value", file("schemas/order.avsc"), Seq(SchemaReference("shop.Money", "shop-money"))),
  SchemaRegistration("shop-money", file("schemas/money.avsc")),
)
```

```bash
sbt schemaRegistryValidate            # do the schemas parse
sbt schemaRegistryTestCompatibility   # would the registry accept them
sbt schemaRegistryRegister            # publish, `shop-money` first
```

`schemaRegistryValidate` needs the parsers of Confluent for Protobuf and JSON Schema in `project/plugins.sbt`; registration and the compatibility check need none. With `schemaRegistryNormalize := true` the registry normalizes what it is given, which can give a subject a new version. More in [publish schemas](docs/how-to/publish-schemas.md).

## Look after the registry

```bash
sbt schemaRegistryListSubjects                    # names, versions, compatibility levels
sbt schemaRegistrySetCompatibility                # the levels written in build.sbt
sbt "schemaRegistryDelete orders-value"           # softly; add --permanent afterwards
```

More in [look after a registry](docs/how-to/manage-registry.md). OAuth and bearer tokens are in [connect to a secured registry](docs/how-to/connect-secured-registry.md).

## Schemas of the tests

The keys act on `Compile` and on `Test`. A setting without a configuration holds for both, `Test /` overrides it, and the tests inherit nothing from `Compile /`. A task without a configuration is that of `Compile`.

```scala
schemaRegistrySubjects        := Seq(RegistrySubject.latest("orders-value"))
Test / schemaRegistrySubjects := Seq(RegistrySubject.latest("orders-fixture-value"))
```

`sbt schemaRegistryDownload` writes to `target/.../schemas`, `sbt Test/schemaRegistryDownload` to `target/.../test-schemas`.

## With code generators

The plugin wires no code generator by itself. Name the folder as a source of the generator and make the generator wait for the download:

```scala
// sbt-avro
Compile / avroUnmanagedSourceDirectories += (Compile / schemaRegistryTargetFolder).value
Compile / avroGenerate := (Compile / avroGenerate).dependsOn(Compile / schemaRegistrySchemaFiles).value

// sbt-avrohugger
Compile / avroSourceDirectories += (Compile / schemaRegistryTargetFolder).value
Compile / avroScalaGenerate := (Compile / avroScalaGenerate).dependsOn(Compile / schemaRegistrySchemaFiles).value
Compile / sourceGenerators += (Compile / avroScalaGenerate).taskValue

// sbt-protoc
Compile / PB.protoSources += (Compile / schemaRegistryTargetFolder).value
Compile / PB.generate := (Compile / PB.generate).dependsOn(Compile / schemaRegistrySchemaFiles).value
```

The settings around these lines, and those for the tests, are in [use the schemas in a build](docs/how-to/use-schemas-in-build.md).

## Migration from 1.x

| 1.x | 2.0 |
|---|---|
| sbt 1.x and 2.x | sbt 2.x only |
| `import org.galaxio.avro.*` | nothing to import: the types are imported by the plugin |
| `schemaRegistryUrl` (one string, addresses separated by commas) | `schemaRegistryUrls` (a `Seq`) |
| `schemaRegistrySubjects` with `RegistrySubject("orders-value", 3)` | `RegistrySubject.pinned("orders-value", 3)` |
| `RegistrySubject.latest("orders-value")` | the same |
| `schemaRegistrySubjectPatterns` | `RegistrySubject.matching("users-.*")` in `schemaRegistrySubjects` |
| `schemaRegistryTargetFolder`, `src/main/avro` by default | the same key, `schemas` under `target` by default |
| `schemaRegistryResolveReferences` | removed: references are always followed |
| `schemaRegistryIncremental` | removed: unchanged files are never read again |
| `schemaRegistryCacheSize` | removed |
| `schemaRegistryAuth`, `schemaRegistryProperties`, `schemaRegistryParallelism`, `schemaRegistryRetries` | the same |
| none | `schemaRegistryTimeout`, `schemaRegistryCleanup`, `schemaRegistrySchemaFiles` |
| `Compile / schemaRegistryDownload`, `Test / schemaRegistryDownload` | the same; without a configuration it is that of `Compile`, and the tests inherit nothing from `Compile /` |
| `RegistryRegistration(subject, file, schemaType, references)` | `SchemaRegistration(subject, file, references)`; the type comes from the extension, or `kind = Some(SchemaKind.Protobuf)` |
| `SchemaReference(name, subject, version)` | the same; the version is left out for another entry of the list |
| `schemaRegistryRegister`, the list in the written order | the same key, in the order of the references |
| `schemaRegistryTestCompatibility`, against the latest version | the same key, against the versions the level of the subject names |
| none | `schemaRegistryValidate`, `schemaRegistryNormalize` |
| `schemaRegistryListSubjects`, `schemaRegistrySubjectFilter` | the same keys |
| none | `schemaRegistrySetCompatibility`, `schemaRegistryDelete`, `SchemaRegistryAuth.OAuth` and `BearerToken` |

`schemaRegistryTimeout` is a `FiniteDuration`; add `import scala.concurrent.duration.*` to `build.sbt` to write `30.seconds`.

To keep the files where 1.x wrote them:

```scala
schemaRegistryTargetFolder := sourceDirectory.value / "main" / "avro"
```

Files that 1.x left there are not the plugin's own for version 2: a file with the same content is kept, a file with other content stops the download.

A subject with a character that Windows refuses, such as the `:` of a context, gets another file name than in 1.x (`a:b` is written as `a_x3Ab`), and so does one named like a Windows device or like such a code (`con.x`, `a_x3Ab`), see [the files](docs/reference/files.md). Delete the file 1.x wrote under the old name: the plugin leaves it in place, and a code generator would see the schema twice.

## Documentation

- [Getting started](docs/tutorials/getting-started.md)
- How-to: [use the schemas in a build](docs/how-to/use-schemas-in-build.md), [publish schemas](docs/how-to/publish-schemas.md), [look after a registry](docs/how-to/manage-registry.md), [connect to a secured registry](docs/how-to/connect-secured-registry.md)
- Reference: [sbt keys](docs/reference/sbt-keys.md), [files of the target folder](docs/reference/files.md)
- [How a download works](docs/explanation/download.md)

## Contributing

```bash
sbt testFull                                                     # unit tests
sbt it/testFull                                                  # against a real registry; needs Docker
scripts/registry.sh up && sbt scripted; scripts/registry.sh down # end to end
sbt "scripted schema-registry/<scenario>"                        # one scenario, with the registry up
sbt benchmarks/Jmh/run                                           # JMH benchmarks
sbt "scalafixAll --check" scalafmtCheckAll                       # lint and format
for t in scripts/*_test.sh .githooks/*_test.sh scripts/test-sbt-upgrade-parity-scope.sh; do bash "$t" || exit 1; done
```

Turn the hooks on once per clone: `brew install lefthook sbt shfmt`, then `scripts/install-hooks.sh`. The commit hook runs the jobs of `lefthook.yml`, and CI checks the same.

## License

[Apache 2.0](LICENSE)

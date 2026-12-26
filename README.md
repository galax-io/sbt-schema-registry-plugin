[![CI](https://github.com/galax-io/sbt-schema-registry-plugin/actions/workflows/ci.yml/badge.svg)](https://github.com/galax-io/sbt-schema-registry-plugin/actions/workflows/ci.yml)
[![Maven Central](https://img.shields.io/maven-central/v/org.galaxio/sbt-schema-registry-plugin_2.12_1.0.svg)](https://central.sonatype.com/artifact/org.galaxio/sbt-schema-registry-plugin)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)
[![Scala Steward badge](https://img.shields.io/badge/Scala_Steward-helping-blue.svg?style=flat&logo=data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAA4AAAAQCAMAAAARSr4IAAAAVFBMVEUAAACHjojlOy5NWlrKzcYRKjGFjIbp293YycuLa3pYY2LSqql4f3pCUFTgSjNodYRmcXUsPD/NTTbjRS+2jomhgnzNc223cGvZS0HaSD0XLjbaSjElhIr+AAAAAXRSTlMAQObYZgAAAHlJREFUCNdNyosOwyAIhWHAQS1Vt7a77/3fcxxdmv0xwmckutAR1nkm4ggbyEcg/wWmlGLDAA3oL50xi6fk5ffZ3E2E3QfZDCcCN2YtbEWZt+Drc6u6rlqv7Uk0LdKqqr5rk2UCRXOk0vmQKGfc94nOJyQjouF9H/wCc9gECEYfONoAAAAASUVORK5CYII=)](https://scala-steward.org)

# SBT Schema Registry Plugin

sbt plugin for managing Avro, Protobuf, and JSON schemas with Confluent Schema Registry. Provides tasks to download schemas (`schemaRegistryDownload`), register local schemas (`schemaRegistryRegister`), test compatibility (`schemaRegistryTestCompatibility`), and inspect subjects (`schemaRegistryListSubjects`).

## Installation

Add the Confluent resolver and plugin to `project/plugins.sbt`:

```sbt
resolvers ++= Seq(
  "Confluent" at "https://packages.confluent.io/maven/",
)

addSbtPlugin("org.galaxio" % "sbt-schema-registry-plugin" % "<plugin-version>")
```

## Compatibility

| sbt version | Plugin Scala version | Plugin artifact                       |
|-------------|----------------------|---------------------------------------|
| 1.x         | 2.12.21              | `sbt-schema-registry-plugin_2.12_1.0` |
| 2.x         | 3.8.4                | `sbt-schema-registry-plugin_sbt2_3`   |

The plugin is cross-built for both sbt major lines, matching sbt's own Scala version—Scala 2.12 for sbt 1.x, Scala 3 for sbt 2.x. It does **not** depend on your application's Scala version (Scala 2.12, 2.13, or 3 projects all use the artifact matching their sbt version).

## Quick Start

Configure the registry URL and subjects in `build.sbt`:

```sbt
import org.galaxio.avro.RegistrySubject

lazy val root = (project in file("."))
  .settings(
    schemaRegistryUrl := "http://localhost:8081",
    schemaRegistrySubjects ++= Seq(
      RegistrySubject("order-value", 2),
      RegistrySubject.latest("user-value"),
    ),
  )
```

Run the download task:

```bash
sbt "Compile / schemaRegistryDownload"
```

Schemas are written to `schemaRegistryTargetFolder` (default: `src/main/avro`) as `<subject>-<version>.<ext>` (`.avsc`, `.proto`, or `.json`).

## Documentation

Full documentation lives under [docs/](docs/README.md), organized into four sections:

- **[Tutorials](docs/tutorials/README.md)** — a step-by-step introductory lesson for registering, checking, and downloading your first Avro schema.
- **[How-to Guides](docs/how-to/README.md)** — task-oriented recipes for build lifecycle hooks, Protobuf/JSON Schema registration, Basic Auth/TLS configuration, and subject discovery.
- **[Reference](docs/reference/README.md)** — exact specifications of all sbt keys, Scala domain types, error models, cache manifest format, and dependency coordinates.
- **[Explanation](docs/explanation/README.md)** — architectural context and design rationale behind the download pipeline, SHA-256 incremental caching, and sbt 1.x/2.x cross-building.

## Contributing

```bash
sbt +compile +test                                                # unit tests on both axes
sbt sbtSchemaRegistryPlugin/test                                  # sbt 2 / Scala 3 alone
sbt sbtSchemaRegistryPlugin2_12/test                              # sbt 1 / Scala 2.12 alone
sbt it/test it2_12/test                                           # integration on both axes; needs Docker
sbt sbtSchemaRegistryPlugin2_12/scripted                          # end to end on sbt 1, every fixture
sbt "sbtSchemaRegistryPlugin/scripted schema-registry/<fixture>"  # end to end on sbt 2, one fixture
sbt sbtSchemaRegistryPlugin/mimaReportBinaryIssues sbtSchemaRegistryPlugin2_12/mimaReportBinaryIssues
rc=0; for t in scripts/*_test.sh .githooks/*_test.sh; do bash "$t" || rc=1; done; [ "$rc" = 0 ]   # the shell suites
scripts/test-sbt-upgrade-parity-scope.sh                          # scope rule of the sbt upgrade parity gate
```

On sbt 2 skip the fixtures of plugins that exist for sbt 1 alone, such as `download-success`.

Turn the hooks on once per clone: `brew install lefthook sbt shfmt`, then `scripts/install-hooks.sh`. The commit hook runs the jobs of `lefthook.yml`, and CI checks the same.

## License

[Apache 2.0](LICENSE)

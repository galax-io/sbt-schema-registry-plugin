# sbt-schema-registry-plugin Documentation

Welcome to the documentation for `sbt-schema-registry-plugin`, an sbt AutoPlugin for downloading, registering, compatibility-checking, and inspecting Avro, Protobuf, and JSON Schema definitions in Confluent Schema Registry.

The documentation is organized by the four Diátaxis quadrants so you can jump straight to the kind of help you need:

## [Tutorials](tutorials/README.md)

Hands-on, step-by-step lessons designed to get you started from an empty project. Start here if you are new to `sbt-schema-registry-plugin` and want a guided walk-through with a local Schema Registry.

## [How-to Guides](how-to/README.md)

Goal-oriented recipes for everyday engineering tasks—integrating schema downloads into compilation or code generation, publishing Avro/Protobuf/JSON schemas in CI, connecting to authenticated or TLS-protected registries, and auditing existing subjects.

## [Reference](reference/README.md)

Authoritative, factual specifications of every public sbt task and setting, Scala domain type, error model, file/manifest format, dependency coordinate, and build/test command.

## [Explanation](explanation/README.md)

Architectural context and design rationale: why the plugin separates sbt wiring from pure domain collaborators, how reference resolution composes with SHA-256 incremental caching, and how a single source tree targets both sbt 1.x and sbt 2.x.

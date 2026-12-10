# About sbt cross-building and schema format loading

`sbt-schema-registry-plugin` is published from a single shared codebase for both sbt 1.x and sbt 2.x, and supports Avro, Protobuf, and JSON Schema without forcing every consumer to pull Protobuf or JSON Schema libraries onto their sbt classpath. Both choices balance compatibility with minimal friction for downstream builds.

## Why the plugin cross-builds by sbt version, not project Scala version

An sbt plugin runs inside **sbt's own build JVM**, not inside the application's compiled runtime. Because sbt 1.x uses Scala 2.12 and sbt 2.x uses Scala 3, the plugin cross-builds two artifacts:

- `_2.12_1.0` (Scala `2.12.21`, targeting sbt `1.12.12+`)
- `_sbt2_3` (Scala `3.8.4`, targeting sbt `2.0.0+`)

Regardless of whether your application compiles with Scala 2.12, Scala 2.13, or Scala 3, `addSbtPlugin("org.galaxio" % "sbt-schema-registry-plugin" % "<version>")` automatically resolves the artifact matching your **sbt launcher** version.

## Why sbt 2.x tasks use `Def.uncached`

In sbt 2.x, tasks are cached by default based on their inputs and return values. Because all four plugin tasks (`schemaRegistryDownload`, `schemaRegistryRegister`, `schemaRegistryTestCompatibility`, and `schemaRegistryListSubjects`) perform side effects—network calls to Schema Registry, writing schema files, or printing live subject listings—and return `Unit`, default task caching in sbt 2.x would treat repeated runs with unchanged sbt settings as cache hits and silently skip execution.

- On sbt 2.x, each task uses `Def.uncached` so it always executes against the registry on every invocation.
- On sbt 1.x, tasks are not cached by default and always execute on invocation.
- On the Scala 2.12 (sbt 1.x) axis, `scala-collection-compat` is included as a dependency to provide `scala.jdk.CollectionConverters` (which is built into the Scala 3 standard library on the sbt 2.x axis).

## Why Protobuf and JSON Schema providers are optional dependencies

Confluent's `kafka-schema-registry-client` bundles `AvroSchema` directly, whereas `ProtobufSchema` (`kafka-protobuf-provider`) and `JsonSchema` (`kafka-json-schema-provider`) live in separate artifacts with substantial transitive dependency graphs (such as Protocol Buffers and Jackson JSON Schema validators).

Forcing those providers onto every consumer's `project/plugins.sbt` classpath would bloat builds that only use Avro and risk classpath conflicts with other sbt plugins. Instead, `Registrar` loads `ProtobufSchema` and `JsonSchema` reflectively via `Class.forName` only when registering or checking compatibility for `SchemaType.Protobuf` or `SchemaType.Json`. If the provider is absent, the plugin fails with an explicit message naming the missing Confluent artifact (`kafka-protobuf-provider` or `kafka-json-schema-provider`). Meanwhile, downloading schemas via `schemaRegistryDownload` inspects the `schemaType` label returned by the registry and writes `.avsc`, `.proto`, or `.json` files directly without needing those parser libraries.

## Related documentation

- For exact versions and artifact coordinates, see [Compatibility and Formats Reference](../reference/compatibility-and-formats.md).
- For adding Protobuf or JSON Schema providers to a project, see [How to validate and publish Avro, Protobuf, and JSON schemas to Schema Registry](../how-to/publish-and-validate-schemas.md).

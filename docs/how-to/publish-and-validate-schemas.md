# How to validate and publish Avro, Protobuf, and JSON schemas to Schema Registry

Use this guide when your repository owns schema definitions (`.avsc`, `.proto`, or `.json`) and you want to check compatibility in CI before registering new versions.

For type definitions and error models, see the [Domain Types Reference](../reference/domain-types.md).

## 1. Add Confluent provider dependencies (Protobuf and JSON Schema only)

Avro support is bundled with the plugin. If you register or test compatibility for **Protobuf** or **JSON Schema**, add the Confluent Maven repository and the corresponding provider artifacts to `project/plugins.sbt`:

```sbt
resolvers ++= Seq(
  "Confluent" at "https://packages.confluent.io/maven/",
)

libraryDependencies ++= Seq(
  "io.confluent" % "kafka-protobuf-provider"    % "8.4.0",
  "io.confluent" % "kafka-json-schema-provider" % "8.4.0",
)
```

Include only the provider(s) you use. (See [Compatibility and Formats Reference](../reference/compatibility-and-formats.md) for tested versions.)

## 2. Declare your schema registrations

Map each target subject to its local UTF-8 file in `build.sbt`. `SchemaType.Avro` is the default; pass `SchemaType.Protobuf` or `SchemaType.Json` explicitly for other formats:

```sbt
import org.galaxio.avro.{RegistryRegistration, SchemaType}

schemaRegistryUrl := sys.env.getOrElse("SCHEMA_REGISTRY_URL", "http://localhost:8081")

schemaRegistryRegistrations := Seq(
  RegistryRegistration("user-value", baseDirectory.value / "src/main/avro/User.avsc"),
  RegistryRegistration("event-value", baseDirectory.value / "src/main/protobuf/Event.proto", SchemaType.Protobuf),
  RegistryRegistration("audit-value", baseDirectory.value / "src/main/json/Audit.json", SchemaType.Json),
)
```

- **If your file extension is non-standard** (for example `.schema`), pass the `SchemaType` explicitly as the third argument; the plugin uses the declared `SchemaType`, not the filename extension.
- **If a schema references another registered schema**, register the base subject first (earlier in `schemaRegistryRegistrations`) and list its `SchemaReference(name, subject, version)` on the dependent registration:

```sbt
import org.galaxio.avro.{RegistryRegistration, SchemaReference}

schemaRegistryRegistrations := Seq(
  RegistryRegistration("base-value", baseDirectory.value / "src/main/avro/Base.avsc"),
  RegistryRegistration(
    subject = "order-value",
    file = baseDirectory.value / "src/main/avro/Order.avsc",
    references = List(SchemaReference("com.example.Base", "base-value", 1)),
  ),
)
```

For Avro, `name` in `SchemaReference` is the full name of the type; for Protobuf, it must match the `import "..."` path; for JSON Schema, it must match the `$ref` string.

- **If the base schema has references of its own**, list only the direct ones on each Avro registration; the plugin finds the rest in the registry.
- **If the task reports `cannot read referenced schema <subject> version <version>`**, check that this version is registered and that its registration comes before the dependent one.

## 3. Gate CI with a compatibility check

Run `schemaRegistryTestCompatibility` in pull request checks before merging or publishing:

```bash
sbt "Compile / schemaRegistryTestCompatibility"
```

- If every schema is compatible (or the subject has no prior versions), the task succeeds.
- If any schema breaks the subject's compatibility rules or fails to parse, the task logs the verbose registry diagnostics and fails the build.

To run compatibility checks automatically during `sbt compile` on sbt 1.x:

```sbt
Compile / compile := (Compile / compile)
  .dependsOn(Compile / schemaRegistryTestCompatibility)
  .value
```

## 4. Publish schemas to the registry

Once compatibility passes, register the configured schemas:

```bash
sbt "Compile / schemaRegistryRegister"
```

The task logs `Registered <subject> → schema ID <id>` for each succeeded subject and fails the build if any registration fails. Re-running with identical schema content is idempotent on Schema Registry and returns the existing schema ID.

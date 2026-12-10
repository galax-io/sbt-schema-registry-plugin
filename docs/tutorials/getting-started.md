# Tutorial: Register, verify, and download your first Avro schema

In this tutorial we will create a minimal sbt project, register an Avro schema in a local Confluent Schema Registry, check a compatible update, and download the versioned schema back into our workspace.

## Prerequisites

We need:

- Java 17 or newer and sbt installed locally.
- A Confluent Schema Registry running at `http://localhost:8081` (for example, started via Docker Compose).
- The latest release version of `sbt-schema-registry-plugin` from [Maven Central](https://central.sonatype.com/artifact/org.galaxio/sbt-schema-registry-plugin) to substitute for `<plugin-version>` below.

## 1. Create the project and enable the plugin

Let us create a fresh working directory `schema-registry-demo` and enter it:

```bash
mkdir -p schema-registry-demo/project schema-registry-demo/src/main/avro
cd schema-registry-demo
```

Now create `project/build.properties` so sbt uses a supported launcher:

```properties
sbt.version=1.13.0
```

Next create `project/plugins.sbt` to add the Confluent resolver and enable `sbt-schema-registry-plugin` (replace `<plugin-version>` with the latest release version):

```sbt
resolvers ++= Seq(
  "Confluent" at "https://packages.confluent.io/maven/",
)

addSbtPlugin("org.galaxio" % "sbt-schema-registry-plugin" % "<plugin-version>")
```

We add the Confluent resolver because `kafka-schema-registry-client` is hosted on Confluent's Maven repository rather than Maven Central—see [Compatibility, File Formats, and Development Reference](../reference/compatibility-and-formats.md).

## 2. Write an Avro schema and configure `build.sbt`

Create `src/main/avro/Order.avsc` with a minimal record definition:

```json
{
  "type": "record",
  "name": "Order",
  "namespace": "com.example",
  "fields": [
    { "name": "id", "type": "long" }
  ]
}
```

Now create `build.sbt` in `schema-registry-demo/`:

```sbt
import org.galaxio.avro.{RegistryRegistration, RegistrySubject}

lazy val root = (project in file("."))
  .settings(
    scalaVersion := "2.13.16",
    schemaRegistryUrl := "http://localhost:8081",
    schemaRegistryRegistrations := Seq(
      RegistryRegistration("orders-value", baseDirectory.value / "src/main/avro/Order.avsc"),
    ),
    schemaRegistrySubjects := Seq(
      RegistrySubject.latest("orders-value"),
    ),
  )
```

Notice that `schemaRegistryRegistrations` points to our local file for pushing, while `schemaRegistrySubjects` tells the download task which subject to pull.

## 3. Register the schema

Run the registration task from `schema-registry-demo/`:

```bash
sbt "Compile / schemaRegistryRegister"
```

The output should look like:

```text
[info] Registered orders-value → schema ID 1
[success] Total time: ...
```

If sbt fails with a connection error, confirm Schema Registry is listening on `http://localhost:8081`.

## 4. Inspect the registered subject

Let us check what the registry now holds by listing subjects:

```bash
sbt schemaRegistryListSubjects
```

The output should look like:

```text
[info] Found 1 subject(s):
[info]   orders-value  (versions: 1, compat: (default))
[success] Total time: ...
```

Notice that `orders-value` is at version `1` and uses the registry's global compatibility mode (`(default)`).

## 5. Check compatibility of an evolved schema

Let us add an optional field with a default value to `src/main/avro/Order.avsc`:

```json
{
  "type": "record",
  "name": "Order",
  "namespace": "com.example",
  "fields": [
    { "name": "id", "type": "long" },
    { "name": "note", "type": "string", "default": "" }
  ]
}
```

Before registering this change, let us verify that it is backward-compatible with version `1`:

```bash
sbt "Compile / schemaRegistryTestCompatibility"
```

The output should look like:

```text
[info] ✓ orders-value is compatible
[success] Total time: ...
```

Now let us register version `2`:

```bash
sbt "Compile / schemaRegistryRegister"
```

We will notice a new schema ID is assigned:

```text
[info] Registered orders-value → schema ID 2
[success] Total time: ...
```

## 6. Download the latest schema and observe incremental caching

Now run the download task:

```bash
sbt "Compile / schemaRegistryDownload"
```

The output should look like:

```text
[info] orders-value: v2: no verified cache entry
[info] Downloading schema orders-value version=latest
[info] Saved schema orders-value to .../schema-registry-demo/src/main/avro/orders-value-2.avsc
[info] Downloaded orders-value (1/1)
[info] 1 downloaded, 0 skipped, 0 failed
[success] Total time: ...
```

Check `src/main/avro/`—we will see `orders-value-2.avsc` alongside `Order.avsc`, containing the version `2` schema returned by the registry.

Let us run the exact same command a second time:

```bash
sbt "Compile / schemaRegistryDownload"
```

This time the output should look like:

```text
[info] orders-value v2 → up to date
[info] 0 downloaded, 1 skipped, 0 failed
[success] Total time: ...
```

Notice that the second run skipped the download because the SHA-256 of `src/main/avro/orders-value-2.avsc` matches the manifest recorded on the first run—see [About the download pipeline and incremental caching](../explanation/download-pipeline-and-caching.md).

## Next steps

- Wire downloads into compilation or code generation: [How to keep build-time schemas synchronized from Schema Registry](../how-to/pull-schemas-into-build.md).
- Configure Protobuf, JSON Schema, or schema references: [How to validate and publish Avro, Protobuf, and JSON schemas to Schema Registry](../how-to/publish-and-validate-schemas.md).
- Look up any setting or task: [sbt Keys Reference](../reference/sbt-keys.md).

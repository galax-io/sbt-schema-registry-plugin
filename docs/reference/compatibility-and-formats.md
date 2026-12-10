# Compatibility and Formats Reference

## Supported sbt and Scala Versions

| Consumer sbt line | Plugin Scala binary | Minimum sbt version | Published artifact |
|---|---|---|---|
| sbt 1.x | Scala `2.12.21` | `1.12.12` | `org.galaxio:sbt-schema-registry-plugin_2.12_1.0` |
| sbt 2.x | Scala `3.8.4` | `2.0.0` | `org.galaxio:sbt-schema-registry-plugin_sbt2_3` |

- **Minimum Java version**: Java `17+`.
- **Consumer project independence**: The plugin executes inside sbt's build JVM; consumer projects targeting Scala `2.12`, `2.13`, or `3` use the artifact matching their **sbt** version, not their application Scala version.

## Dependencies and Maven Resolvers

- **Required resolver**: `"Confluent" at "https://packages.confluent.io/maven/"`
- **Bundled runtime dependency**: `"io.confluent" % "kafka-schema-registry-client" % "8.4.0"`
- **Scala 2.12 axis only**: `"org.scala-lang.modules" %% "scala-collection-compat" % "2.14.0"`
- **Optional provider dependencies** (must be added to `project/plugins.sbt` when registering or testing compatibility for Protobuf or JSON Schema; tested with `7.5.0` and `8.4.0`):
  - `"io.confluent" % "kafka-protobuf-provider" % "<version>"`
  - `"io.confluent" % "kafka-json-schema-provider" % "<version>"`

---

## Output File Layout

`schemaRegistryDownload` writes each downloaded schema to `schemaRegistryTargetFolder` using UTF-8 encoding and the naming pattern:

```text
<schemaRegistryTargetFolder>/<subject>-<version>.<ext>
```

| `SchemaType` | Registry `schemaType` label | File extension (`<ext>`) |
|---|---|---|
| `SchemaType.Avro` | `"AVRO"` (or `null`/absent) | `avsc` |
| `SchemaType.Protobuf` | `"PROTOBUF"` | `proto` |
| `SchemaType.Json` | `"JSON"` | `json` |

---

## Incremental Cache Manifest Format

When `schemaRegistryIncremental` is `true`, `schemaRegistryDownload` stores its manifest at:

```text
<streams.value.cacheDirectory>/.schema-versions.json
```

Schema (format version `2`):

```json
{
  "schemaCache": {
    "format": 2,
    "entries": [
      {
        "registry": "http://localhost:8081",
        "subject": "order-value",
        "version": 1,
        "file": "order-value-1.avsc",
        "sha256": "<64 lowercase hex characters>"
      }
    ]
  }
}
```

- **Registry key normalization**:
  - Any `userinfo@` segment in the URL authority (including comma-separated URL lists) is stripped.
  - If `schemaRegistryProperties` contains a non-empty `"bearer.auth.logical.cluster"`, `#bearer.auth.logical.cluster=<value>` is appended to the registry key.
- **Entry validation**: On read, entries with path separators in `subject`, unexpected filenames (not matching `<subject>-<version>.<ext>`), or non-64-char hex `sha256` values are ignored. If the JSON document is malformed or has an unsupported format version, a warning is logged and an empty manifest is used.

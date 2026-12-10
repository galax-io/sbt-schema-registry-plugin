# Compatibility, File Formats, and Development Reference

## Supported sbt and Scala Versions

Defined in `build.sbt`, `project/build.properties`, and `project/Dependencies.scala`:

| Consumer sbt line | Plugin Scala binary | Target `pluginCrossBuild / sbtVersion` | CI scripted sbt versions | Published artifact |
|---|---|---|---|---|
| sbt 1.x | Scala `2.12.21` | `1.12.12` | `1.12.12`, `1.13.0` | `org.galaxio:sbt-schema-registry-plugin_2.12_1.0` |
| sbt 2.x | Scala `3.8.4` | `2.0.0` | `2.0.0`, `2.0.9` | `org.galaxio:sbt-schema-registry-plugin_sbt2_3` |

- **Build launcher**: sbt `2.0.9` (`project/build.properties`), Java `17+`.
- **Consumer project independence**: The plugin executes inside sbt's build JVM; consumer projects targeting Scala `2.12`, `2.13`, or `3` use the artifact matching their **sbt** version, not their application Scala version.
- **MiMa baseline**: Binary compatibility is checked on both axes against `1.9.0`.

## Dependencies and Maven Resolvers

Defined in `build.sbt` and `project/Dependencies.scala`:

- **Required resolver**: `"Confluent" at "https://packages.confluent.io/maven/"`
- **Bundled runtime dependency**: `"io.confluent" % "kafka-schema-registry-client" % "8.4.0"`
- **Scala 2.12 axis only**: `"org.scala-lang.modules" %% "scala-collection-compat" % "2.14.0"`
- **Optional provider dependencies** (must be added to `project/plugins.sbt` when registering or testing compatibility for Protobuf or JSON Schema; tested with `8.4.0` in `it` and `7.5.0` in scripted tests):
  - `"io.confluent" % "kafka-protobuf-provider" % "<version>"`
  - `"io.confluent" % "kafka-json-schema-provider" % "<version>"`

---

## Output File Layout

`Downloader.writeSchema` writes each downloaded schema to `schemaRegistryTargetFolder` using UTF-8 encoding and the naming pattern:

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

Schema (`CacheManifest`, format version `2`):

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

- **Registry key normalization** (`CacheManifest.registryOf`):
  - Any `userinfo@` segment in the URL authority (including comma-separated URL lists) is stripped.
  - If `schemaRegistryProperties` contains a non-empty `"bearer.auth.logical.cluster"`, `#bearer.auth.logical.cluster=<value>` is appended to the registry key.
- **Entry validation**: On read, entries with path separators in `subject`, unexpected filenames (not matching `<subject>-<version>.<ext>`), or non-64-char hex `sha256` values are ignored. If the JSON document is malformed or has an unsupported format version, a warning is logged and an empty manifest is used.

---

## Build, Test, and CI Commands

From `AGENTS.md`, `build.sbt`, `lefthook.yml`, and `.github/workflows/ci.yml`:

| Command | Scope | External requirements |
|---|---|---|
| `sbt scalafmtAll scalafmtSbt` | Format Scala and `.sbt` sources | None |
| `sbt scalafmtCheckAll scalafmtSbtCheck` | Check formatting (CI `Check Formatting`) | None |
| `sbt +compile +test` | Compile (with `-Xfatal-warnings` / `-Werror`) and run unit tests on both axes | None |
| `sbt sbtSchemaRegistryPlugin/test` | Unit tests on sbt 2 / Scala 3 axis only | None |
| `sbt sbtSchemaRegistryPlugin2_12/test` | Unit tests on sbt 1 / Scala 2.12 axis only | None |
| `sbt it/test it2_12/test` | Integration tests on both axes | Docker |
| `sbt sbtSchemaRegistryPlugin2_12/scripted` | All scripted e2e fixtures on sbt 1 (`1.12.12` default) | Docker |
| `sbt "project sbtSchemaRegistryPlugin" 'set scriptedSbt := "2.0.9"' "scripted schema-registry/<fixture>"` | Single scripted e2e fixture on sbt 2 | Docker |
| `sbt sbtSchemaRegistryPlugin/mimaReportBinaryIssues sbtSchemaRegistryPlugin2_12/mimaReportBinaryIssues` | Check binary compatibility against `1.9.0` | None |

Note: `.sbtopts` passes `--server` so sbt 2's thin client treats multi-argument invocations as separate commands.

### Scripted Fixtures Skipped on sbt 2.x

CI (`.github/workflows/ci.yml`) automatically skips fixtures on sbt 2.x that either carry an `sbt2-skip` marker file or declare an external `addSbtPlugin` other than `sbt-schema-registry-plugin`:

| Fixture | Reason skipped on sbt 2.x |
|---|---|
| `download-success` | `project/plugins.sbt` adds `sbt-avrohugger` `2.17.0` (no sbt 2 build) |
| `hook-compile` | `sbt2-skip` marker: overrides `Compile / compile`, which requires `Def.uncached` on sbt 2 |
| `hook-empty-subjects` | `sbt2-skip` marker: same `Compile / compile` override pattern as `hook-compile` |

### Release Tag Workflow

Defined in `.github/workflows/release.yml`:

- Triggered on pushing a `v*` tag sitting on `main` or `release/*`.
- Runs `sbt +compile +test` and `sbt ci-release` (which runs `+publishSigned` to publish both `_2.12_1.0` and `_sbt2_3` under the same version).
- Generates release notes from Conventional Commits via `git-cliff` (`cliff.toml`) and creates a GitHub Release.

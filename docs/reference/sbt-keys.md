# sbt Keys Reference

All public tasks and settings are defined in `org.galaxio.avro.SchemaDownloaderPlugin.autoImport`. Because `SchemaDownloaderPlugin` sets `trigger = allRequirements`, every key is automatically in scope in `build.sbt` when the plugin is enabled in `project/plugins.sbt`.

## Tasks

Root-level tasks delegate to `Compile`: invoking `sbt schemaRegistryDownload` runs `Compile / schemaRegistryDownload`, and the same applies to `schemaRegistryRegister`, `schemaRegistryTestCompatibility`, and `schemaRegistryListSubjects`.

On sbt 2.x, all four tasks use `Def.uncached` so they always execute rather than returning a cached result.

### `schemaRegistryDownload`

- **Signature**: `taskKey[Unit]` (root alias delegates to `Compile / schemaRegistryDownload`)
- **Inputs**: `schemaRegistryUrl`, `schemaRegistryTargetFolder`, `schemaRegistrySubjects`, `schemaRegistrySubjectPatterns`, `schemaRegistryCacheSize`, `schemaRegistryAuth`, `schemaRegistryProperties`, `schemaRegistryIncremental`, `schemaRegistryParallelism`, `schemaRegistryRetries`, `schemaRegistryResolveReferences`
- **Behavior**:
  1. Validates `schemaRegistryParallelism` (`1..32`) and `schemaRegistryRetries` (`0..10`) before opening a registry client.
  2. If both `schemaRegistrySubjects` and `schemaRegistrySubjectPatterns` are empty, logs a warning and exits without contacting the registry.
  3. Resolves `schemaRegistrySubjectPatterns` against `client.getAllSubjects` (each matched subject resolves to `RegistrySubject.Latest`; explicit `schemaRegistrySubjects` entries take precedence when deduplicated by subject name).
  4. When `schemaRegistryResolveReferences` is `true`, performs a breadth-first walk from all root subjects to include transitive schema references at their pinned versions. The schemas of one level of the walk are read concurrently.
  5. When `schemaRegistryIncremental` is `true`, checks `.schema-versions.json` under `streams.value.cacheDirectory` and skips downloading any `(registry, subject, version)` entry whose on-disk file exists and matches the recorded SHA-256 hash.
  6. Downloads remaining subjects concurrently (bounded by `schemaRegistryParallelism`) writing `<subject>-<version>.<ext>` into `schemaRegistryTargetFolder`, and updates `.schema-versions.json` with newly written entries.
- **Registry requests**: The stages run one after another, each with at most `schemaRegistryParallelism` simultaneous reads. Retries depend on the read and on the failure:

  | Read | Temporary failure | Permanent failure |
  |---|---|---|
  | List of subjects for `schemaRegistrySubjectPatterns` | up to `schemaRegistryRetries` retries | not retried |
  | Schemas read by the reference walk | up to `schemaRegistryRetries` retries | not retried |
  | Latest version, when `schemaRegistryResolveReferences` is `false` | not retried; the schema is downloaded again | not retried; the subject fails |
  | Schema text | up to `schemaRegistryRetries` retries | not retried |

  A temporary failure is a connection error, a timeout, HTTP 429 or HTTP 5xx. A permanent failure is any other HTTP 4xx.
- **Errors**: Fails the sbt task if validation fails, pattern compilation fails, subject listing fails, reference resolution fails (fail-fast on first failing subject), or any subject download fails.
- **Example**:

```sbt
sbt "Compile / schemaRegistryDownload"
```

### `schemaRegistryRegister`

- **Signature**: `taskKey[Unit]` (root alias delegates to `Compile / schemaRegistryRegister`)
- **Inputs**: `schemaRegistryUrl`, `schemaRegistryRegistrations`, `schemaRegistryCacheSize`, `schemaRegistryAuth`, `schemaRegistryProperties`
- **Behavior**:
  1. If `schemaRegistryRegistrations` is empty, logs a warning and exits without contacting the registry.
  2. Reads each local schema file as UTF-8, builds a Confluent `ParsedSchema` for its `SchemaType` (`Avro`, `Protobuf`, or `Json`) with any declared `SchemaReference` entries, and calls `client.register(subject, parsed)`. When an Avro schema uses a type from another schema, the declared references and the references behind them are read from the registry.
  3. Logs `Registered <subject> → schema ID <id>` for each succeeded registration.
- **Errors**: Collects all per-registration errors (`FileNotFound`, `FileReadFailed`, `RegistrationFailed`, including missing `kafka-protobuf-provider` or `kafka-json-schema-provider` on the sbt plugin classpath) and fails the sbt task if one or more registrations failed. A reference that cannot be read is reported as `cannot read referenced schema <subject> version <version>`.
- **Example**:

```sbt
sbt "Compile / schemaRegistryRegister"
```

### `schemaRegistryTestCompatibility`

- **Signature**: `taskKey[Unit]` (root alias delegates to `Compile / schemaRegistryTestCompatibility`)
- **Inputs**: `schemaRegistryUrl`, `schemaRegistryRegistrations`, `schemaRegistryCacheSize`, `schemaRegistryAuth`, `schemaRegistryProperties`
- **Behavior**:
  1. If `schemaRegistryRegistrations` is empty, logs a warning and exits without contacting the registry.
  2. Reads each local file in `schemaRegistryRegistrations`, builds a `ParsedSchema` in the same way as `schemaRegistryRegister`, and calls `client.testCompatibilityVerbose(subject, parsed)`.
  3. Categorizes each registration as `Compatible`, `Incompatible` (with verbose server messages), or `Failed` (local read, parse, or transport error) and logs the per-subject outcome.
- **Errors**: Fails the sbt task if any registration is `Incompatible` or `Failed`.
- **Example**:

```sbt
sbt "Compile / schemaRegistryTestCompatibility"
```

### `schemaRegistryListSubjects`

- **Signature**: `taskKey[Unit]` (root alias delegates to `Compile / schemaRegistryListSubjects`)
- **Inputs**: `schemaRegistryUrl`, `schemaRegistrySubjectFilter`, `schemaRegistryParallelism`, `schemaRegistryCacheSize`, `schemaRegistryAuth`, `schemaRegistryProperties`
- **Behavior**:
  1. Validates `schemaRegistryParallelism` (`1..32`).
  2. Fetches all subjects via `client.getAllSubjects`, sorts them lexicographically, and applies `schemaRegistrySubjectFilter` (case-insensitive substring match on the subject name) before fetching per-subject details.
  3. Fetches `getAllVersions` and `getCompatibility` concurrently (bounded by `schemaRegistryParallelism`). Subject-level compatibility lookup is best-effort: missing overrides or lookup errors render as `(default)`.
  4. Logs each subject with its version range (`none`, single version `v`, or `first..last`) and compatibility level.
- **Errors**: Fails the sbt task if `schemaRegistryParallelism` is out of range, `getAllSubjects` fails, or `getAllVersions` fails for any matched subject.
- **Example**:

```sbt
sbt schemaRegistryListSubjects
```

---

## Settings

| Setting | Type | Default | Limits / Notes |
|---|---|---|---|
| `schemaRegistryUrl` | `String` | `"http://localhost:8081"` | Registry base URL, or several comma-separated URLs of one registry |
| `schemaRegistryTargetFolder` | `File` | `sourceDirectory.value / "main" / "avro"` | Output directory for downloaded files (`src/main/avro` in standard layouts) |
| `schemaRegistrySubjects` | `Seq[RegistrySubject]` | `Seq()` | Explicit subjects (`Pinned` or `Latest`) to download |
| `schemaRegistrySubjectPatterns` | `Seq[String]` | `Seq()` | Java regex patterns matched against full subject names (`Matcher.matches()`) |
| `schemaRegistryRegistrations` | `Seq[RegistryRegistration]` | `Seq()` | Local schema files and subjects used by `schemaRegistryRegister` and `schemaRegistryTestCompatibility` |
| `schemaRegistryCacheSize` | `Int` | `200` | Identity map capacity passed to `CachedSchemaRegistryClient` (`Downloader.defaultCacheSize`) |
| `schemaRegistryAuth` | `Option[SchemaRegistryAuth]` | `None` | Authentication credentials (`BasicAuth` password is masked as `***` in `toString`) |
| `schemaRegistryProperties` | `Map[String, String]` | `Map.empty` | Additional Confluent client configuration properties |
| `schemaRegistryIncremental` | `Boolean` | `true` | Skip downloading `(registry, subject, version)` entries verified by SHA-256 |
| `schemaRegistryParallelism` | `Int` | `4` | `1..32` (`1` runs sequentially without a thread pool) |
| `schemaRegistryRetries` | `Int` | `3` | `0..10` (`0` disables retries; used by `schemaRegistryDownload` for temporary failures) |
| `schemaRegistryResolveReferences` | `Boolean` | `true` | Transitively download referenced schemas at pinned versions |
| `schemaRegistrySubjectFilter` | `Option[String]` | `None` | Case-insensitive substring filter for `schemaRegistryListSubjects` |

### `schemaRegistryUrl`

- **Signature**: `settingKey[String]`
- **Default**: `"http://localhost:8081"`
- **Limits**: One URL or a comma-separated list. Spaces around the URLs and empty parts are dropped. When a URL does not answer, the Confluent client tries the next one. The list works in all four tasks, with or without `schemaRegistryAuth` and `schemaRegistryProperties`. In incremental cache keys, any `userinfo@` segment in the authority is stripped.
- **Example**:

```sbt
schemaRegistryUrl := "https://registry-1.example.com:8081,https://registry-2.example.com:8081"
```

### `schemaRegistryTargetFolder`

- **Signature**: `settingKey[File]`
- **Default**: `sourceDirectory.value / "main" / "avro"`
- **Limits**: Created automatically (including parent directories) when writing downloaded schemas.
- **Example**:

```sbt
schemaRegistryTargetFolder := baseDirectory.value / "target" / "schemas"
```

### `schemaRegistrySubjects`

- **Signature**: `settingKey[Seq[RegistrySubject]]`
- **Default**: `Seq()`
- **Limits**: Subject names containing `/` or `\` fail download with `DownloadError.InvalidSubjectName`.
- **Example**:

```sbt
import org.galaxio.avro.RegistrySubject

schemaRegistrySubjects ++= Seq(
  RegistrySubject("order-value", 2),
  RegistrySubject.latest("user-value"),
)
```

### `schemaRegistrySubjectPatterns`

- **Signature**: `settingKey[Seq[String]]`
- **Default**: `Seq()`
- **Limits**: Patterns are compiled as Scala `Regex` and evaluated with `pattern.matcher(name).matches()` (full-string match, not substring search). Invalid regex syntax fails with `DownloadError.InvalidPattern`. Matched subjects resolve as `RegistrySubject.Latest`.
- **Example**:

```sbt
schemaRegistrySubjectPatterns := Seq("""order-.*-value""", """.*\.events""")
```

### `schemaRegistryRegistrations`

- **Signature**: `settingKey[Seq[RegistryRegistration]]`
- **Default**: `Seq()`
- **Limits**: Shared by `schemaRegistryRegister` and `schemaRegistryTestCompatibility`. Files are read as UTF-8.
- **Example**:

```sbt
import org.galaxio.avro.{RegistryRegistration, SchemaType}

schemaRegistryRegistrations := Seq(
  RegistryRegistration("user-value", baseDirectory.value / "src/main/avro/User.avsc"),
  RegistryRegistration("event-value", baseDirectory.value / "src/main/protobuf/Event.proto", SchemaType.Protobuf),
)
```

### `schemaRegistryCacheSize`

- **Signature**: `settingKey[Int]`
- **Default**: `200` (`Downloader.defaultCacheSize`)
- **Limits**: Passed as `identityMapCapacity` to `CachedSchemaRegistryClient`.
- **Example**:

```sbt
schemaRegistryCacheSize := 500
```

### `schemaRegistryAuth`

- **Signature**: `settingKey[Option[SchemaRegistryAuth]]`
- **Default**: `None`
- **Limits**: When `Some(SchemaRegistryAuth.BasicAuth(user, pass))` is set, the plugin injects `"basic.auth.credentials.source" -> "USER_INFO"` and `"basic.auth.user.info" -> s"$user:$pass"` into the Confluent client configuration, overriding matching keys in `schemaRegistryProperties`.
- **Example**:

```sbt
import org.galaxio.avro.SchemaRegistryAuth

schemaRegistryAuth := Some(SchemaRegistryAuth.BasicAuth("user", "password"))
```

### `schemaRegistryProperties`

- **Signature**: `settingKey[Map[String, String]]`
- **Default**: `Map.empty`
- **Limits**: Passed to `CachedSchemaRegistryClient`. If `"bearer.auth.logical.cluster"` is present and non-empty, its value is included in the incremental cache registry key. When this map or `schemaRegistryAuth` is set, `schemaRegistryDownload` passes `max.retries` `0` to the client unless this map contains `max.retries`; a value given here adds the client's own retries to every attempt counted by `schemaRegistryRetries`. When this map or `schemaRegistryAuth` is set, the plugin also passes `schema.registry.ssl.endpoint.identification.algorithm` `https` unless this map contains that key, so the certificate of the registry has to name its host; `none` or an empty value turns the check off. The client certificate then comes only from `schema.registry.ssl.keystore.*`, not from the settings of the JVM.
- **Example**:

```sbt
schemaRegistryProperties := Map(
  "schema.registry.ssl.truststore.location" -> "/path/to/truststore.jks",
  "schema.registry.ssl.truststore.password" -> "changeit",
)
```

### `schemaRegistryIncremental`

- **Signature**: `settingKey[Boolean]`
- **Default**: `true`
- **Limits**: When `false`, bypasses reading and writing `.schema-versions.json` and downloads all resolved subjects.
- **Example**:

```sbt
schemaRegistryIncremental := false
```

### `schemaRegistryParallelism`

- **Signature**: `settingKey[Int]`
- **Default**: `4`
- **Limits**: Integer in `1..32` (`ParallelDownloader.MaxParallelism = 32`). Values outside this range fail with `DownloadError.InvalidParallelism` in both `schemaRegistryDownload` and `schemaRegistryListSubjects`. A value of `1` executes sequentially with no thread pool; values `> 1` use a fixed thread pool of size `min(parallelism, items.size)` with a 30-minute await timeout (`BoundedParallel`).
- **Example**:

```sbt
schemaRegistryParallelism := 8
```

### `schemaRegistryRetries`

- **Signature**: `settingKey[Int]`
- **Default**: `3`
- **Limits**: Integer in `0..10` (`ParallelDownloader.MaxRetries = 10`). Values outside this range fail with `DownloadError.InvalidRetryConfig`. Applies to temporary failures in `schemaRegistryDownload`, with exponential backoff: `100ms * 2.0^(attempt - 1)` (`100ms`, `200ms`, `400ms`, ...). One read sends at most `(schemaRegistryRetries + 1) × number of URLs` requests; the JVM may repeat a request whose connection was dropped.
- **Example**:

```sbt
schemaRegistryRetries := 5
```

### `schemaRegistryResolveReferences`

- **Signature**: `settingKey[Boolean]`
- **Default**: `true`
- **Limits**: When `true`, `ReferenceResolver` walks declared schema references breadth-first using `(subject, version)` identity. Cycle-safe; fails on the first reference that cannot be read, after its retries.
- **Example**:

```sbt
schemaRegistryResolveReferences := false
```

### `schemaRegistrySubjectFilter`

- **Signature**: `settingKey[Option[String]]`
- **Default**: `None`
- **Limits**: Used by `schemaRegistryListSubjects`. Evaluated via `SubjectListing.nameMatches` (case-insensitive substring check). `None` or `Some("")` matches all subjects.
- **Example**:

```sbt
schemaRegistrySubjectFilter := Some("order")
```

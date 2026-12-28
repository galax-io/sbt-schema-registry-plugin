# Domain Types and Error Model Reference

Public Scala types live in package `org.galaxio.avro`.

## Build Configuration Types

### `RegistrySubject`

- **Signature**: `sealed trait RegistrySubject` with `def name: String`
- **Subtypes**:
  - `RegistrySubject.Pinned(name: String, version: Int)` — targets an exact integer version via `client.getByVersion(name, version, false)`.
  - `RegistrySubject.Latest(name: String)` — resolves the latest version at task execution time via `client.getLatestSchemaMetadata(name)`.
- **Factory methods** (`object RegistrySubject`):
  - `apply(name: String, version: Int): RegistrySubject` → `Pinned(name, version)`
  - `apply(name: String, version: Option[Int] = None): RegistrySubject` → `Pinned` if `Some`, `Latest` if `None`
  - `latest(name: String): RegistrySubject` → `Latest(name)`
- **Example**:

```sbt
import org.galaxio.avro.RegistrySubject

val s1 = RegistrySubject("orders-value", 3)
val s2 = RegistrySubject.latest("users-value")
```

### `RegistryRegistration`

- **Signature**: `final case class RegistryRegistration(subject: String, file: File, schemaType: SchemaType = SchemaType.Avro, references: List[SchemaReference] = Nil)`
- **Parameters**:
  - `subject` — target subject name in Schema Registry
  - `file` — local UTF-8 schema file to read
  - `schemaType` — schema format (`SchemaType.Avro` by default)
  - `references` — referenced schemas to attach (`Nil` by default)
- **Example**:

```sbt
import org.galaxio.avro.{RegistryRegistration, SchemaReference, SchemaType}

val reg = RegistryRegistration(
  subject = "order-value",
  file = baseDirectory.value / "src/main/avro/Order.avsc",
  schemaType = SchemaType.Avro,
  references = List(SchemaReference("com.example.Customer", "customer-value", 1)),
)
```

### `SchemaType`

- **Signature**: `sealed abstract class SchemaType(val extension: String, val registryLabel: String) extends Product with Serializable`
- **Values** (`SchemaType.values: List[SchemaType]`):

| Case object | `extension` | `registryLabel` | Provider class (`Registrar`) |
|---|---|---|---|
| `SchemaType.Avro` | `"avsc"` | `"AVRO"` | `io.confluent.kafka.schemaregistry.avro.AvroSchema` (bundled) |
| `SchemaType.Protobuf` | `"proto"` | `"PROTOBUF"` | `io.confluent.kafka.schemaregistry.protobuf.ProtobufSchema` (`kafka-protobuf-provider`) |
| `SchemaType.Json` | `"json"` | `"JSON"` | `io.confluent.kafka.schemaregistry.json.JsonSchema` (`kafka-json-schema-provider`) |

- **Lookup methods**:
  - `fromExtension(ext: String): Either[RegistryError, SchemaType]`
  - `fromRegistryLabel(label: String): Either[RegistryError, SchemaType]` — treats `null` as `"AVRO"`; returns `Left(RegistryError.UnsupportedSchemaType(...))` for unknown labels.

### `SchemaReference`

- **Signature**: `final case class SchemaReference(name: String, subject: String, version: Int)`
- **Parameters**:
  - `name` — logical reference name used inside the dependent schema (e.g. Avro record full name, Protobuf import path, or JSON Schema `$ref` value)
  - `subject` — referenced subject in Schema Registry
  - `version` — exact integer version of the referenced subject

### `SchemaRegistryAuth`

- **Signature**: `sealed trait SchemaRegistryAuth`
- **Subtypes**:
  - `SchemaRegistryAuth.BasicAuth(username: String, password: String)` — HTTP Basic authentication (`USER_INFO`). `toString` returns `s"BasicAuth($username,***)"` so passwords are masked in sbt logs and `show schemaRegistryAuth` output.

---

## Results and Error ADTs

### `RegisteredSchema`

- **Signature**: `final case class RegisteredSchema(subject: String, schemaId: Int)`
- **Usage**: Returned by `Registrar.registerAll` on success.

### `CompatibilityResult` and `CompatibilityReport`

- **Signature**: `sealed trait CompatibilityResult extends Product with Serializable { def subject: String }`
- **Subtypes**:
  - `CompatibilityResult.Compatible(subject: String)`
  - `CompatibilityResult.Incompatible(subject: String, messages: List[String])`
  - `CompatibilityResult.Failed(subject: String, cause: RegistryError)`
- **`CompatibilityReport`**: `final case class CompatibilityReport(results: List[CompatibilityResult])` with `compatible`, `incompatible`, `failed` projections and `def isSuccess: Boolean = incompatible.isEmpty && failed.isEmpty`.

### `SubjectInfo` and `SubjectListing`

- **Signature**:
  - `final case class SubjectInfo(name: String, versions: List[Int], compatibility: Option[String])` with `versionRange: String` (`"none"`, `"v"`, or `"first..last"`)
  - `final case class SubjectListing(subjects: List[SubjectInfo])` with `size: Int` and `SubjectListing.nameMatches(name: String, filter: String): Boolean`

### `DownloadError`

- **Signature**: `sealed trait DownloadError { def message: String; def cause: Option[Throwable] = None }`
- **Subtypes**:
  - `InvalidSubjectName(name: String)` — subject contains `/` or `\`
  - `SchemaFetchFailed(subject: String, error: Throwable)` — registry fetch failure (retried by `RetryPolicy` unless the registry answered with an HTTP 4xx other than 429)
  - `WriteError(path: Path, error: Throwable)` — filesystem directory creation or write failure
  - `UnsupportedSchemaType(schemaType: String, subject: String)` — unknown `schemaType` returned by registry
  - `InvalidPattern(pattern: String, error: Throwable)` — invalid regex in `schemaRegistrySubjectPatterns`
  - `SubjectListFailed(error: Throwable)` — `getAllSubjects` or parallel metadata fetch failure (retried by `schemaRegistryDownload` under the same condition)
  - `SubjectVersionsFetchFailed(subject: String, error: Throwable)` — `getAllVersions` failure for a subject
  - `ManifestParseError(error: Throwable)` — invalid `.schema-versions.json` content
  - `InvalidParallelism(value: Int)` — `schemaRegistryParallelism` outside `1..32`
  - `InvalidRetryConfig(value: Int)` — `schemaRegistryRetries` outside `0..10`

### `RegistryError`

- **Signature**: `sealed trait RegistryError { def message: String; def cause: Option[Throwable] = None }`
- **Subtypes**:
  - `FileNotFound(path: File)`
  - `FileReadFailed(path: File, error: Throwable)`
  - `RegistrationFailed(subject: String, error: Throwable)`
  - `CompatibilityCheckFailed(subject: String, error: Throwable)`
  - `UnsupportedSchemaType(ext: String)`

---

## Core Orchestration Components

These objects/classes in `org.galaxio.avro` implement the plugin's responsibilities:

- `Downloader` (`object Downloader` / `final class Downloader`): builds `CachedSchemaRegistryClient` (`defaultCacheSize = 200`) and fetches and writes `<subject>-<version>.<ext>` via `schemaSubjectToFile`.
- `DownloadOrchestrator` (`DownloadConfig`, `DownloadSummary`): runs validation, pattern resolution, reference expansion, incremental planning, bounded-parallel download, and manifest updates.
- `SubjectResolver` (`SubjectSpec`, `DownloadPlan`): compiles regex patterns and merges `Exact` and `Pattern` subjects (preserving first occurrence by subject name).
- `ReferenceResolver` (`ResolvedSchema`): tail-recursive breadth-first graph walk over `SchemaReference` using `(subject, version)` identity.
- `ParallelDownloader` (`MaxParallelism = 32`, `MaxRetries = 10`) and `BoundedParallel` (30-minute await timeout): bounded-concurrency execution with `RetryPolicy` (`maxRetries = 3`, `initialDelayMs = 100`, `backoffMultiplier = 2.0`).
- `Registrar`: reads UTF-8 files, constructs `ParsedSchema` (including reflective loading of `ProtobufSchema` and `JsonSchema`), and registers subjects.
- `CompatibilityChecker`: runs `testCompatibilityVerbose` per `RegistryRegistration` and produces `CompatibilityReport`.
- `SubjectExplorer`: lists sorted subjects, applies `SubjectListing.nameMatches`, and fetches versions and best-effort compatibility concurrently.
- `VersionManifest` / `IncrementalResolver`: retained as public compatibility API from 1.10.4; `schemaRegistryDownload` uses the format-2 `.schema-versions.json` SHA-256 cache instead.

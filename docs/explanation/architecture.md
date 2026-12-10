# About the plugin architecture

`sbt-schema-registry-plugin` sits between an sbt build and a Confluent Schema Registry instance. Its internal structure follows a strict single-responsibility design: sbt task wiring, pipeline orchestration, Confluent client calls, and pure planning logic are kept in separate components so each layer can evolve and be tested independently.

## System context

```mermaid
C4Context
  title System Context — sbt-schema-registry-plugin
  Person(dev, "Build Engineer", "Configures schema subjects, registrations, and lifecycle hooks in build.sbt")
  System(plugin, "sbt-schema-registry-plugin", "sbt AutoPlugin running in sbt's JVM to download, register, list, and check schemas")
  System_Ext(registry, "Confluent Schema Registry", "Stores versioned Avro, Protobuf, and JSON schemas and evaluates compatibility")
  System_Ext(fs, "Build Workspace and Cache", "Stores downloaded schema files and the .schema-versions.json cache manifest")
  Rel(dev, plugin, "Configures settings and runs tasks in", "sbt")
  Rel(plugin, registry, "Fetches, registers, lists, and checks schemas", "HTTP / HTTPS")
  Rel(plugin, fs, "Writes schema files and updates manifest", "Local File I/O")
```

Because the plugin runs as a single library inside sbt's build JVM rather than a multi-service application, there is only one runtime container; the System Context view captures the full system boundary.

## Why responsibilities are separated

Early versions of small sbt plugins often mix `SettingKey` extraction, HTTP client construction, file I/O, and error handling inside a single plugin object. That pattern makes behavior hard to verify without starting a full sbt launcher and a Dockerized registry for every edge case.

Instead, `SchemaDownloaderPlugin` acts solely as the sbt adapter:

- It reads sbt settings, validates early user inputs, opens a `CachedSchemaRegistryClient` via `Using.resource`, and translates domain errors (`DownloadError` or `RegistryError`) into sbt build failures (`sys.error`).
- All domain logic lives in focused Scala collaborators (`DownloadOrchestrator`, `SubjectResolver`, `ReferenceResolver`, `CachePlanner`, `ParallelDownloader`, `Downloader`, `Registrar`, `CompatibilityChecker`, and `SubjectExplorer`).

## Why dependencies are injected

Domain collaborators accept a `SchemaRegistryClient` (or pure functions such as `(String, Option[Int]) => Either[DownloadError, ResolvedSchema]` and `Path => FileDigest`) rather than constructing HTTP clients or reading global state internally.

This choice gives two practical benefits:

1. **Fast unit testing of pure rules:** Graph traversal (`ReferenceResolver`), cache decisions (`CachePlanner`), and error partitioning (`Registrar`, `CompatibilityChecker`) are tested with simple in-memory stubs and mock collaborators without touching Docker or the filesystem.
2. **Real wire verification at the integration boundary:** Because `Downloader`, `Registrar`, `CompatibilityChecker`, `SubjectExplorer`, and `SubjectResolver` accept any `SchemaRegistryClient`, integration suites pass a real `CachedSchemaRegistryClient` talking to Testcontainers Kafka and Schema Registry containers—catching Confluent client quirks (such as nullable `getReferences` lists or boxed `java.lang.Integer` versions) that unit mocks cannot reveal.

## Related documentation

- For exact class and method signatures, see [Domain Types Reference](../reference/domain-types.md).
- For details on how the download stages fit together, see [About the download pipeline and incremental caching](download-pipeline-and-caching.md).

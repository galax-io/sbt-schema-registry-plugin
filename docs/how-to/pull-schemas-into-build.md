# How to keep build-time schemas synchronized from Schema Registry

Use this guide when a service needs schemas from Confluent Schema Registry available locally during compilation or code generation (for example, before `sbt-avrohugger` or another Avro/Protobuf generator runs).

For full key signatures and default values, see the [sbt Keys Reference](../reference/sbt-keys.md).

## 1. Choose how subjects are selected

- **If you want reproducible builds**, pin each subject to an integer version in `build.sbt`:

```sbt
import org.galaxio.avro.RegistrySubject

schemaRegistryUrl := sys.env.getOrElse("SCHEMA_REGISTRY_URL", "http://localhost:8081")

schemaRegistrySubjects ++= Seq(
  RegistrySubject("com.example.OrderCreated-value", 3),
  RegistrySubject("com.example.Customer-value", 1),
)
```

- **If you want the newest schema version on every build**, use `RegistrySubject.latest`:

```sbt
schemaRegistrySubjects += RegistrySubject.latest("com.example.OrderUpdated-value")
```

- **If you consume a family of subjects without enumerating each one**, match full subject names with Java regex patterns (matched subjects download at their latest version; explicit entries in `schemaRegistrySubjects` take precedence on name collisions):

```sbt
schemaRegistrySubjectPatterns := Seq("""order-.*-value""", """.*\.events""")
```

- **If downloaded schemas are saved in a non-default directory** (for example, to feed a specific code generator), override `schemaRegistryTargetFolder`:

```sbt
schemaRegistryTargetFolder := baseDirectory.value / "target" / "schemas"
```

## 2. Control referenced schemas and download speed

- **If your schemas reference other subjects**, leave `schemaRegistryResolveReferences` at its default (`true`) so transitive dependencies are downloaded automatically at their pinned reference versions. Set it to `false` only if you intentionally want the root subjects alone.
- **If you download many subjects in CI**, increase concurrency or retries within their allowed bounds:

```sbt
schemaRegistryParallelism := 8 // 1..32
schemaRegistryRetries     := 5 // 0..10
```

- **If the registry runs on several nodes**, list their addresses so that the build goes on when one of them is down:

```sbt
schemaRegistryUrl := "https://registry-1.example.com:8081,https://registry-2.example.com:8081"
```

For which failures are retried, see [`schemaRegistryDownload`](../reference/sbt-keys.md#schemaregistrydownload).

## 3. Hook the download into your build lifecycle

- **Recommended (works on both sbt 1.x and sbt 2.x):** wire `schemaRegistryDownload` into `Compile / sourceGenerators` so schemas are fetched before downstream code generators and compilation run:

```sbt
Compile / sourceGenerators += Def.task {
  (Compile / schemaRegistryDownload).value
  Seq.empty[File]
}.taskValue
```

- **On sbt 1.x only:** you can alternatively attach `dependsOn` directly to `Compile / compile`:

```sbt
Compile / compile := (Compile / compile)
  .dependsOn(Compile / schemaRegistryDownload)
  .value
```

(On sbt 2.x, overriding `Compile / compile` directly without `Def.uncached` is rejected by sbt's task cache check; use the `sourceGenerators` hook above.)

## 4. Force a fresh download when needed

Incremental caching (`schemaRegistryIncremental := true`) skips files whose on-disk SHA-256 matches the last downloaded manifest entry. If you need to re-fetch and overwrite every file on disk once, pass `schemaRegistryIncremental := false`:

```bash
sbt 'set schemaRegistryIncremental := false' "Compile / schemaRegistryDownload"
```

## Troubleshooting missing subjects

- **404 / `Subject not found`:** subject names are case-sensitive. Verify the exact name and available versions against the registry:

```bash
curl "$SCHEMA_REGISTRY_URL/subjects/<subject-name>/versions"
```

- **Invalid subject name error:** subject names containing `/` or `\` are rejected by `Downloader` before fetching or writing the schema file.

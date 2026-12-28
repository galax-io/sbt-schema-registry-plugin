# About the download pipeline and incremental caching

Downloading schemas in `schemaRegistryDownload` is organized as a staged pipeline rather than a simple loop over `schemaRegistrySubjects`. The order of those stages and the design of the incremental cache solve several subtle correctness problems that arise when schemas evolve, reference each other, or come from multiple registries.

## Why the download pipeline runs in this order

`DownloadOrchestrator` executes four logical steps before writing files:

1. **Pattern resolution (`SubjectResolver`)**: Regex patterns in `schemaRegistrySubjectPatterns` are expanded into `RegistrySubject.Latest` entries and combined with explicit `schemaRegistrySubjects`. Explicit entries come first during deduplication by subject name so a pinned version in `schemaRegistrySubjects` always overrides a wildcard match that would otherwise pull `latest`.
2. **Transitive reference resolution (`ReferenceResolver`)**: Starting from the resolved roots, the plugin walks schema references breadth-first, level by level, and resolves every referenced schema to a concrete `RegistrySubject.Pinned(subject, version)`.
3. **Incremental planning**: Each expanded `(subject, version)` is checked against `.schema-versions.json` and the SHA-256 digest of the file on disk.
4. **Bounded-parallel fetch and manifest update (`ParallelDownloader` + `Downloader`)**: Only uncached or modified entries are fetched and written, after which newly saved files are recorded in the manifest.

Putting **reference resolution before incremental caching** is essential. If incremental planning ran first and skipped a cached root schema, the plugin would never inspect that root's metadata and would silently miss transitive references that were deleted locally or added in a newly resolved `latest` version. Discovering the full dependency closure first guarantees completeness while still letting already-present referenced files be skipped during the cache check.

## Why reference resolution uses two deduplication keys

Schema reference graphs can form diamonds (two schemas referencing a shared base) or cycles, and different roots can legitimately depend on different versions of the same referenced subject.

To handle all three cases without infinite loops or dropped versions, `ReferenceResolver` maintains two distinct sets during its breadth-first walk:

- **Enqueued requests `(subject, Option[Int])`**: prevents queuing the same `Latest` or `Pinned` request twice before its concrete version is known.
- **Visited resolutions `(subject, Int)`**: records resolved schema identities once metadata is fetched.

Using `(subject, version)` as the final identity means shared references are downloaded once, cycles terminate cleanly, and two schemas pinning `v1` and `v2` of a shared dependency both keep their respective files on disk (`<subject>-1.<ext>` and `<subject>-2.<ext>`).

## Why incremental caching verifies SHA-256 per registry

Earlier versions of the plugin (`1.10.4`) tracked only a `subject → version` map (`VersionManifest`). That approach had three limitations:

- Switching between staging and production registries (or between Confluent Cloud logical clusters behind the same host) could collide on subject and version numbers.
- Switching a pinned dependency from `v1` to `v2` and back to `v1` treated `v1` as stale even though `<subject>-1.<ext>` was still intact on disk.
- Deleting or editing a schema file in `src/main/avro` was invisible if the manifest still recorded the matching version number.

The format-2 `.schema-versions.json` manifest resolves these issues by keying entries on `(registry, subject, version)` and recording the SHA-256 digest of the written bytes. The registry key strips `userinfo@` credentials from the URL (so credential changes do not invalidate the cache or leak secrets into the manifest) and appends `bearer.auth.logical.cluster` when configured. A cached file is skipped only when its current SHA-256 on disk matches the recorded hash. Files from older versions are intentionally left on disk so switching back avoids re-downloading.

## Why parallel reads need several clients

Confluent's client reads a schema by version number under a lock of its own. With one client, eight parallel reads would wait for each other, and `schemaRegistryParallelism` would change nothing but the number of waiting threads. The plugin therefore gives each simultaneous read by version its own client and reuses the clients that are free.

The latest version of a subject is different: that read takes no lock, and the client remembers the answer for a minute. The plugin asks for it through one shared client, so reads that follow each other closely get the same answer and the registry is usually asked once per subject. When references are resolved, the walk also replaces every `Latest` with the version it found, and the later stages use that number.

The reference walk goes level by level for a similar reason. The schemas of one level are known in advance and can be read together, while the next level is unknown until they arrive. A long chain of references gains little from parallelism; a wide set of schemas gains a lot.

## Why only temporary failures are retried

A retry helps when the next attempt can end differently. A dropped connection, a timeout, an overloaded registry (HTTP 429) or a server error (5xx) may pass in a moment. A wrong password or an unknown subject will not, and neither will an invalid regex pattern, an unknown schema type or a local `WriteError`: repeating them only delays the answer.

One read is an exception. When references are not resolved, the plugin first asks for the latest version only to see whether the file on disk is still current. If that question fails for a temporary reason, the plugin does not repeat it but downloads the schema, and the download has retries of its own.

Confluent's client can retry too, and it starts doing so as soon as it gets any setting, even a password. Two layers of retries multiply: three retries in each make sixteen requests instead of four. The plugin keeps its own layer, which also covers builds without settings, and turns the client's off unless the build sets `max.retries` itself.

## Related documentation

- For manifest format and settings bounds, see [Compatibility and Formats Reference](../reference/compatibility-and-formats.md).
- For configuring incremental mode, patterns, or references in a build, see [How to keep build-time schemas synchronized from Schema Registry](../how-to/pull-schemas-into-build.md).

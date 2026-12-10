# Explanation

Explanation pages step back from day-to-day commands to examine *why* `sbt-schema-registry-plugin` is designed the way it is—covering architectural boundaries, ordering guarantees, caching trade-offs, and cross-build constraints.

## Architecture and runtime behavior

- [About the plugin architecture](architecture.md) — system context, single-responsibility collaborators, and why dependencies are injected for unit and integration testing.
- [About the download pipeline and incremental caching](download-pipeline-and-caching.md) — why pattern expansion and transitive reference resolution precede SHA-256 cache planning, how cycle-safe resolution works, and why only fetch errors are retried.
- [About sbt cross-building and schema format loading](cross-build-and-schema-formats.md) — how one codebase targets both sbt 1.x and sbt 2.x (`PluginCompat` / `Def.uncached`) and why Protobuf and JSON Schema providers are loaded reflectively as optional dependencies.

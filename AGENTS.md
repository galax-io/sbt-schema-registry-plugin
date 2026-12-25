# sbt-schema-registry-plugin — Agent Guide

sbt plugin for downloading Avro schemas from Confluent Schema Registry. Published plugin — treat public sbt keys and task behavior as compatibility-sensitive.

## Role

Principal Engineer: Scala 2.12 and 3, sbt plugin API, Confluent Schema Registry, Avro. The principles of this repository are in `.specify/memory/constitution.md`.

## Stack

Cross-built from one source tree for two axes: **Scala 2.12 → sbt 1.x** (artifact `_2.12_1.0`) and **Scala 3.8.x → sbt 2.x** (artifact `_sbt2_3`). Built from an sbt 2.0.9 launcher; Java 17+. Axis mapping in `build.sbt` (a `projectMatrix` with one row per Scala version + `pluginCrossBuild / sbtVersion`); dependency versions in `project/Dependencies.scala`. Row IDs: `sbtSchemaRegistryPlugin` / `it` (Scala 3) and `sbtSchemaRegistryPlugin2_12` / `it2_12` (Scala 2.12). sbt-version-only API differences (e.g. `Def.uncached`) live behind `PluginCompat` in `plugin/src/main/scala-2.12` / `plugin/src/main/scala-3`; almost all code is shared in `plugin/src/main/scala`.

## Commands

```bash
# hooks         scripts/install-hooks.sh once per clone (brew install lefthook sbt shfmt); the hook runs lefthook.yml, CI checks the same
# install       sbt +update +Test/compile scalafmtCheckAll scalafmtSbtCheck sbtSchemaRegistryPlugin/mimaReportBinaryIssues sbtSchemaRegistryPlugin2_12/mimaReportBinaryIssues coverage +update coverageOff
# test          sbt +compile +test
# compat        sbt sbtSchemaRegistryPlugin/mimaReportBinaryIssues sbtSchemaRegistryPlugin2_12/mimaReportBinaryIssues
sbt sbtSchemaRegistryPlugin/test                                  # sbt-2 / Scala-3 axis only
sbt sbtSchemaRegistryPlugin2_12/test                              # sbt-1 / Scala-2.12 axis only
sbt it/test it2_12/test                                           # integration both axes (Docker required)
sbt sbtSchemaRegistryPlugin2_12/scripted                          # sbt-1 plugin e2e (all fixtures)
sbt "sbtSchemaRegistryPlugin/scripted schema-registry/<fixture>"  # sbt-2 e2e (skip sbt-1-only-plugin fixtures, e.g. download-success)
rc=0; for t in scripts/*_test.sh .githooks/*_test.sh; do bash "$t" || rc=1; done; [ "$rc" = 0 ]   # shell suites
scripts/test-sbt-upgrade-parity-scope.sh                          # scope rule of the sbt upgrade parity gate
```

A change is done when the tests above pass and the jobs of `lefthook.yml`, the formatters and linters, find nothing; run them by hand where the hook does not run. The `# release-check` lines are what the release checks besides: run one when the change touches what it checks.

`.sbtopts` passes `--server`: sbt 2's default thin client would read `sbt a b c` as a single command line.

## Structure

```
plugin/src/main/scala/org/galaxio/avro/        # plugin core + domain (shared by both axes)
plugin/src/main/scala-2.12/org/galaxio/avro/   # PluginCompat seam — sbt-1 axis (Def.uncached no-op)
plugin/src/main/scala-3/org/galaxio/avro/      # PluginCompat seam — sbt-2 axis (Def.uncached native)
plugin/src/test/scala/org/galaxio/avro/        # unit tests (mock client via mockito-scala)
it/src/test/scala/org/galaxio/avro/            # integration tests (Testcontainers — real Schema Registry + Kafka)
plugin/src/sbt-test/                           # scripted e2e tests (sbt plugin test framework)
```

## Architecture

Each class owns one responsibility. `SchemaDownloaderPlugin` wires sbt tasks → `Downloader` fetches → `RegistrySubject` (sealed ADT: Pinned/Latest) models subjects → `DownloadError` (sealed ADT) models failures as `Either`. `SchemaRegistryAuth` handles credentials. `ReferenceResolver` is a pure, tail-recursive BFS that transitively expands schema references (identity = subject+version) via an injected `fetch`; it runs between wildcard-expansion and incremental-skip in the download task. Inject dependencies; don't construct internally.

## Test Model

The test rules are the constitution's Principle III; this is how each layer runs.

| Layer | What it covers | Run |
|---|---|---|
| unit | plugin logic with a mocked client, no external services; `plugin/src/test/` | `sbt +test` |
| integration | real Schema Registry and Kafka in Testcontainers (Docker); `it/src/test/` | `sbt it/test it2_12/test` |
| end-to-end | sbt task behavior, scripted fixtures in `plugin/src/sbt-test/` | `sbt sbtSchemaRegistryPlugin2_12/scripted` |
| shell | scripts and git hooks, hermetic bash suites | `bash <suite>_test.sh` |

## Boundaries

**Always:** preserve backward compat for published public APIs and any downstream consumers. `build.sbt` and `project/` = dependency truth, `.github/workflows/` = CI/release truth.

**Ask first**, when the task or its spec does not already say so: a new or upgraded dependency, a breaking change of a published API or a serialized format, a change of how a release is built or published, a licence change, a change of the name, type or semantics of a public sbt key. Others depend on these, and a published version cannot be taken back. With no one to answer, leave that part undone and say so in the answer.

**Never:** rename, retype or remove a public sbt key; mock Schema Registry HTTP where a real integration path exists; write explanatory comments inside function, method, or test bodies (comments are strictly for package/declaration documentation and mandatory tool directives); when changing code that holds such a comment, remove it and rework the code it excuses.

## Release

The maintainer releases from `galax-io/galaxio-sdlc-backlog` with `scripts/release.sh sbt-schema-registry-plugin [vX.Y.Z]`; a patch is tagged on `release/X.Y.0` after a cherry-pick. The pushed `v*` tag starts `.github/workflows/release.yml` here: it refuses a tag that is not on `main` or `release/*`, runs `sbt +compile +test`, publishes to Maven Central with sbt-ci-release and creates the GitHub Release; its notes come from git-cliff (`cliff.toml`).

One tag cross-publishes both axes (`_2.12_1.0` and `_sbt2_3`) under one version. Never delete a release tag once the Sonatype deployment has started, which leaves the deployment stuck, and never reuse a version number: Sonatype Central rejects duplicates permanently.

## Public sbt Keys (compatibility-sensitive — never rename/retype/remove)

### Task keys (`taskKey[Unit]`)
- `schemaRegistryDownload` — download schemas from registry
- `schemaRegistryRegister` — register schemas to registry
- `schemaRegistryTestCompatibility` — check schema compatibility
- `schemaRegistryListSubjects` — list subjects in the registry

### Setting keys
- `schemaRegistryUrl: String` — registry URL (required)
- `schemaRegistryTargetFolder: File` — output dir for downloads
- `schemaRegistrySubjects: Seq[RegistrySubject]`
- `schemaRegistryRegistrations: Seq[RegistryRegistration]`
- `schemaRegistryCacheSize: Int`
- `schemaRegistryAuth: Option[SchemaRegistryAuth]`
- `schemaRegistryProperties: Map[String, String]`
- `schemaRegistrySubjectPatterns: Seq[String]`
- `schemaRegistryIncremental: Boolean`
- `schemaRegistryParallelism: Int`
- `schemaRegistryRetries: Int`
- `schemaRegistryResolveReferences: Boolean`
- `schemaRegistrySubjectFilter: Option[String]`

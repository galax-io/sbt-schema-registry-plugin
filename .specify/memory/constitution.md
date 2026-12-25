# sbt-schema-registry-plugin Constitution

## Core Principles

### I. Backward Compatibility

All published sbt keys, task names, and public API surface MUST remain
backward-compatible. Breaking changes require a major version bump,
migration documentation, and explicit user approval before implementation.

Adding a new build or runtime target (e.g. a second sbt/Scala axis) MUST be
additive: every existing published artifact keeps its coordinates, keys,
types, and observable behavior unchanged. A new axis only adds a new artifact.

Rationale: This is a published sbt plugin consumed by external users.
Unexpected breakage erodes trust and blocks downstream builds.

### II. Single Responsibility Architecture

Each class MUST own exactly one responsibility. `SchemaDownloaderPlugin`
wires sbt tasks, `Downloader` fetches schemas, `RegistrySubject` models
subjects as a sealed ADT, `DownloadError` models failures as `Either`,
`SchemaRegistryAuth` handles credentials. Dependencies MUST be injected,
never constructed internally.

sbt-version-only API differences (e.g. `Def.uncached`) MUST be isolated
behind a single compatibility seam (`PluginCompat`, in version-specific
source directories), keeping the shared source tree free of axis branching.

Complexity beyond single responsibility MUST be justified with a documented
rationale.

Rationale: Clear ownership makes the codebase navigable and testable.
Injected dependencies enable unit testing without real infrastructure.

### III. Test-First Development (NON-NEGOTIABLE)

- Every behavior change is driven by a test that failed first, run via the verified commands in
  `.specify/memory/tdd-profile.md`: a test exists and has been observed failing, for the right
  reason, before the code that makes it pass; failure output is recorded in
  `specs/<feature>/tdd/cycle-log.md`.
- Test tasks are not optional: `tasks.md` places each behavior's test task before its
  implementation task, and the implementation task is not started until the test is red.
- Tests are never weakened, skipped, deleted, or filtered out to reach green. When a test
  and the code disagree, `spec.md` decides which is wrong.
- Every acceptance criterion in `spec.md` has at least one acceptance test that exercises the
  real entry point.
- Refactoring happens only on a green suite while keeping behavior tests intact.
- Test strength is verified, not assumed: mutation testing on the changed files where a
  mutation tool exists, and a deliberate-mutant spot check where it does not.
- Refactoring never changes a test in the same commit as a behavior change.

Unit tests (`sbt sbtSchemaRegistryPlugin2_12/testOnly` and
`sbt sbtSchemaRegistryPlugin/testOnly`) run without external services.
Integration tests (`sbt it/testOnly`, `sbt it2_12/testOnly`) use Testcontainers
with real Schema Registry + Kafka. Plugin end-to-end tests (`sbt scripted`)
validate sbt task behavior. NEVER mock Schema Registry HTTP where a real
integration path exists.

When the project is cross-built, the unit and integration suites MUST pass
on every supported axis, and the e2e (scripted) suite MUST run on each axis
for every fixture whose dependencies resolve there.

The test stack is ScalaTest with mockito-scala (unit), Testcontainers
(integration) and sbt scripted (end to end).

Rationale: Real-service tests caught regressions that mocks would miss.
The three-tier test strategy covers unit logic, protocol correctness,
and plugin wiring independently.

### IV. Trunk-Based Release Discipline

`main` is trunk. Release branches (`release/X.Y.0`) are cut from `main`
for stabilization. Tags (`vX.Y.Z`) on `release/*` or `main` trigger
automated publishing via `sbt-ci-release`. Version numbers MUST NOT be
reused. Release tags MUST NOT be deleted after deployment starts. Patch
releases cherry-pick fixes from `main` onto release branches.

A single version tag MUST cross-publish all axes under one version number
(no per-axis version divergence).

Every minor version has its own `release/X.Y.0` branch, named by its
version: `release/1.2.0` holds `v1.2.0`, `v1.2.1` and later patches.

Rationale: Tag-driven releases with CI automation eliminate manual
publishing errors. Sonatype Central permanently rejects duplicate
versions, so reuse causes irrecoverable failures.

### V. Format and Verify Before Commit

`scalafmtAll` and `scalafmtSbt` MUST pass before every commit. Code MUST
compile with fatal warnings enabled on every axis (`-Xfatal-warnings` on
Scala 2.12, `-Werror` on Scala 3) — no warnings tolerated.

The only permitted warning suppressions are narrowly-scoped `-Wconf` rules
for deprecations that have no single source form accepted by all supported
Scala versions (e.g. `_` type wildcards, `: _*` vararg splices). Each such
rule MUST be message-scoped (not category- or file-wide) and carry a comment
explaining why a shared-source fix is impossible.

- **Documentation-only comments:** Code comments MUST be used strictly for documentation
  attached to packages or declarations (public API docs, docstrings, generated or contract
  documentation) and mandatory tool directives (`// Deprecated:`, `//nolint:` with reason,
  `//go:`, `# shellcheck disable=`, action SHA version pins, or compiler-warning suppressions).
  Explanatory comments inside function, method, or test bodies — whether explaining what or
  why, or excusing hacks, workarounds, or unclear code — are FORBIDDEN: fix the underlying
  code or design so it is self-explanatory. Where code you change holds such a comment, remove
  it and rework the code it excuses.

Rationale: Consistent formatting eliminates review noise. Fatal warnings
prevent gradual quality erosion; scoping the unavoidable cross-version
deprecations keeps the gate strict without forking source per axis.

### VI. Published Artifacts, Toolchain and Dependencies

- One source tree is cross-built for Scala 2.12 (the sbt 1.x axis, 1.12.x) and Scala 3.x (the
  sbt 2.x axis, 2.0.0 or later). These are sbt's Scala versions, not a consumer project's. Both
  axes use the autoplugin API and are keyed on the Scala binary version.
- The published artifacts are `_2.12_1.0` (sbt 1.x) and `_sbt2_3` (sbt 2.x), released to Maven
  Central through sbt-ci-release and Sonatype under the Apache 2.0 license.
- Java 17 or later is required. The runtime dependency is Confluent's
  `kafka-schema-registry-client`.
- A new dependency or a major upgrade MUST be approved before it is added.
- The axis versions (`scala3`, `sbt2`) are bumped by hand and pinned exactly, never `<latest>`
  or a snapshot; `scala3` MUST match the Scala version the targeted sbt 2.x ships.

Rationale: these decide what a consumer's build can resolve and run; a version or dependency that
moves unnoticed changes the published artifacts.

## Governance

- This constitution supersedes every other practice document in the repository; `AGENTS.md`
  MUST agree with it, and where the two conflict this document wins.
- It is changed by a pull request that the maintainer merges. An amendment states its rationale,
  and one that changes how existing work is done carries a migration plan.
- Versioning: MAJOR — a principle is removed or redefined incompatibly; MINOR — a principle is
  added or materially expanded; PATCH — wording with no change of meaning.
- A plan's Constitution Check names only the principles the change touches.

**Version**: 2.1.0 | **Ratified**: 2026-06-14 | **Last Amended**: 2026-12-25

# sbt-schema-registry-plugin Constitution

Until the 2.0 code replaces it, `main` holds the 1.x code, built for sbt 1.x and sbt 2.x, and CI
tests both builds. Principle II, and what principles III, V, VI and VII say about builds, compiler
flags, test commands and benchmarks, describe the 2.0 code.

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

### II. Modular Architecture and Safe Behavior

Each module MUST own one responsibility and offer an interface much smaller than what it hides.
The core MUST NOT depend on sbt. Confluent client types MUST NOT appear outside the registry
adapter and the schema format parsers. Dependencies MUST be injected, never constructed internally.
Complexity beyond a single responsibility MUST be justified with a documented rationale.

- Only transient failures (network errors, HTTP `429` and `5xx`) MAY be retried; a retried write
  MUST first check what the registry has already done.
- Secrets MUST NOT appear in logs, error messages or `toString`.
- The plugin MUST NOT write outside its target folders or delete a file it did not create.
- The public API MUST NOT expose Kafka or Gatling types.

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

Unit tests (`sbt sbtSchemaRegistryPlugin/testOnly`) run without external services.
Integration tests (`sbt it/testOnly`) use Testcontainers
with real Schema Registry + Kafka. Plugin end-to-end tests (`sbt scripted`)
validate sbt task behavior. NEVER mock Schema Registry HTTP where a real
integration path exists.

Every capability of the previous major version MUST have an end-to-end scenario, or a recorded
reason for its removal, before `X.0.0` is released; a pre-release MAY ship without some of them.

The test stack is ScalaTest with mockito-scala (unit), Testcontainers
(integration) and sbt scripted (end to end).

Rationale: Real-service tests caught regressions that mocks would miss.
The three-tier test strategy covers unit logic, protocol correctness,
and plugin wiring independently.

### IV. Trunk-Based Release Discipline

`main` is trunk. Release branches (`release/X.Y.0`) are cut from `main`
for stabilization. Tags (`vX.Y.Z`, or `vX.Y.Z-Mn` for a pre-release) on `release/*` or `main` trigger
automated publishing via `sbt-ci-release`. Version numbers MUST NOT be
reused. Release tags MUST NOT be deleted after deployment starts. Patch
releases cherry-pick fixes from `main` onto release branches.

Once `main` no longer holds the 1.x code, a 1.x fix MUST be made on its release branch by a pull
request into it. After 2.0.0 is released, 1.x MUST receive only security and crash fixes.

Every minor version has its own `release/X.Y.0` branch, named by its
version: `release/1.2.0` holds `v1.2.0`, `v1.2.1` and later patches.

Rationale: Tag-driven releases with CI automation eliminate manual
publishing errors. Sonatype Central permanently rejects duplicate
versions, so reuse causes irrecoverable failures.

### V. Format and Verify Before Commit

`scalafmtAll` and `scalafmtSbt` MUST pass before every commit. Code MUST
compile with fatal warnings enabled (`-Werror`): no warnings tolerated.

A warning suppression is permitted only where no source form compiles without the warning; it
MUST be message-scoped (not category- or file-wide) and carry a comment explaining why.

- **Documentation-only comments:** Code comments MUST be used strictly for documentation
  attached to packages or declarations (public API docs, docstrings, generated or contract
  documentation) and mandatory tool directives (`// Deprecated:`, `//nolint:` with reason,
  `//go:`, `# shellcheck disable=`, action SHA version pins, or compiler-warning suppressions).
  Explanatory comments inside function, method, or test bodies — whether explaining what or
  why, or excusing hacks, workarounds, or unclear code — are FORBIDDEN: fix the underlying
  code or design so it is self-explanatory. Where code you change holds such a comment, remove
  it and rework the code it excuses.

Rationale: Consistent formatting eliminates review noise. Fatal warnings
prevent gradual quality erosion; scoping the unavoidable suppressions keeps the gate strict.

### VI. Published Artifacts, Toolchain and Dependencies

- The plugin is built for sbt 2.x (2.0.0 or later) with Scala 3, sbt's Scala version and not a
  consumer project's, and uses the autoplugin API. sbt 1.x is served only by the 1.x releases.
- The published artifact is `_sbt2_3`, released to Maven Central through sbt-ci-release and
  Sonatype under the Apache 2.0 license.
- Java 17 or later is required. The runtime dependency is Confluent's
  `kafka-schema-registry-client`.
- A new dependency or a major upgrade MUST be approved before it is added.
- The versions `scala3` and `sbt2` are bumped by hand and pinned exactly, never `<latest>`
  or a snapshot; `scala3` MUST match the Scala version the targeted sbt 2.x ships.

Rationale: these decide what a consumer's build can resolve and run; a version or dependency that
moves unnoticed changes the published artifacts.

### VII. Performance Is Guarded

- The number of requests sent to the registry for a given input is behavior: tests MUST assert it.
- Work whose cost grows with the number of schemas (resolving the schema graph, ordering a
  publication, synchronising files) MUST have JMH benchmarks.
- CI MUST compile the benchmarks. A regression of such work against its base MUST be fixed or
  accepted by the maintainer.

Rationale: the plugin runs in every build of its consumer; a slowdown no test sees is paid each
time.

## Governance

- This constitution supersedes every other practice document in the repository; `AGENTS.md`
  MUST agree with it, and where the two conflict this document wins.
- It is changed by a pull request that the maintainer merges. An amendment states its rationale,
  and one that changes how existing work is done carries a migration plan.
- Versioning: MAJOR — a principle is removed or redefined incompatibly; MINOR — a principle is
  added or materially expanded; PATCH — wording with no change of meaning.
- A plan's Constitution Check names only the principles the change touches.

**Version**: 3.0.0 | **Ratified**: 2026-06-14 | **Last Amended**: 2026-12-29

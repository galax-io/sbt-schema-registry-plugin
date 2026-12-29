# sbt-schema-registry-plugin — Agent Guide

sbt 2 plugin that downloads, registers and checks Avro, Protobuf and JSON Schema schemas of a Confluent Schema Registry. Published plugin — treat public sbt keys and task behavior as compatibility-sensitive. Version 2 is a rewrite. Until its modules replace it, `main` holds the 1.x code, built for sbt 1.x and sbt 2.x, with `plugin/src/main/scala-2.12` and `plugin/src/main/scala-3` beside the shared sources.

## Role

Principal Engineer: Scala 3, sbt 2 plugin API, Confluent Schema Registry, Avro, Protobuf, JSON Schema. The principles of this repository are in `.specify/memory/constitution.md`.

## Stack

2.0 is built with Scala 3.8.x for sbt 2.x (artifact `_sbt2_3`); Java 17+. Dependency versions in `project/Dependencies.scala`. sbt 1.x is served only by the 1.x releases.

## Structure

```
plugin/src/main/scala/       # plugin sources
plugin/src/test/scala/       # unit tests
it/src/test/scala/           # integration tests (Testcontainers — real Schema Registry + Kafka)
plugin/src/sbt-test/         # scripted e2e tests (sbt plugin test framework)
```

Read [`CODESTYLE.md`](CODESTYLE.md) before you write or review Scala.

## Architecture

In 2.0 the plugin layer turns sbt keys into calls of the core and holds no logic, and the core does not import sbt.
Its modules, added with the 2.0 code: `Registry` is the only module that talks to the registry, behind a port; `Sync` brings schemas from the registry to files; `Publish` takes files to the registry; `Formats` parses Avro, Protobuf and JSON Schema. Inject dependencies; don't construct internally.

## Test Model

The test rules are the constitution's Principle III; this is what each layer covers.

| Layer | What it covers |
|---|---|
| unit | logic, no external services; `plugin/src/test/` |
| integration | real Schema Registry and Kafka in Testcontainers (Docker); `it/src/test/` |
| end-to-end | sbt task behavior, scripted fixtures in `plugin/src/sbt-test/` |
| shell | scripts and git hooks, hermetic bash suites |

`.sbtopts` passes `--server`: sbt 2's default thin client would read `sbt a b c` as a single command line.

## Boundaries

**Always:** preserve backward compat for published public APIs and any downstream consumers. `build.sbt` and `project/` = dependency truth, `.github/workflows/` = CI/release truth.

**Ask first**, when the task or its spec does not already say so: a new or upgraded dependency, a breaking change of a published API or a serialized format, a change of how a release is built or published, a licence change, a change of the name, type or semantics of a public sbt key. Others depend on these, and a published version cannot be taken back. With no one to answer, leave that part undone and say so in the answer.

**Never:** rename, retype or remove a public sbt key within a major version; mock Schema Registry HTTP where a real integration path exists; write explanatory comments inside function, method, or test bodies (comments are strictly for package/declaration documentation and mandatory tool directives); when changing code that holds such a comment, remove it and rework the code it excuses.

## Release

The maintainer releases by pushing a tag: `vX.Y.Z` on `release/X.Y.0`, which is cut from `main`; a pre-release tag `vX.Y.Z-Mn` goes on a release branch or on `main`. A patch is tagged on its release branch after a cherry-pick of the fix from `main`. Once `main` no longer holds the 1.x code, a 1.x fix is made by a pull request into its release branch; after 2.0.0 is released, 1.x gets only security and crash fixes. The pushed `v*` tag starts `.github/workflows/release.yml`: it refuses a tag that is not on `main` or `release/*`, runs `sbt +compile +test`, publishes to Maven Central with sbt-ci-release and creates the GitHub Release; its notes come from git-cliff (`cliff.toml`).

Never delete a release tag once the Sonatype deployment has started, which leaves the deployment stuck, and never reuse a version number: Sonatype Central rejects duplicates permanently.

## Public sbt Keys (compatibility-sensitive)

The keys of 2.0 are defined by its specs. Within a major version a key keeps its name, type and meaning. The keys of 1.x belong to the 1.x releases.

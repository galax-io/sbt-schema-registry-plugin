---
detected_at: 1ed9f99
ecosystems: [scala, shell]
default: scala
stacks:
  scala:
    cwd: .
    runner: sbt 2 (ScalaTest)
    single: null
    file: 'sbt -batch "sbtSchemaRegistryPlugin/testOnly {file}"'
    suite: 'sbt -batch sbtSchemaRegistryPlugin/testFull it/testFull'
    watch: null
    coverage: 'sbt -batch clean coverage sbtSchemaRegistryPlugin/testFull sbtSchemaRegistryPlugin/coverageReport coverageOff'
    mutation: null
    acceptance: 'scripts/registry.sh up && sbt -batch scripted'
    property: null
    approval: null
    contract: 'sbt -batch it/testFull'
    test_glob: "{core,plugin,it}/src/test/scala/**/*Spec.scala"
    exemplar:
      unit: core/src/test/scala/org/galaxio/schemaregistry/SchemaSpec.scala
      acceptance: plugin/src/sbt-test/schema-registry/download/test
    helpers:
      - core/src/test/scala/org/galaxio/schemaregistry/InMemoryRegistry.scala
      - plugin/src/scripted-fixtures
  shell:
    cwd: .
    runner: bash
    single: null
    file: 'bash {file}'
    suite: 'for t in scripts/*_test.sh scripts/test-sbt-upgrade-parity-scope.sh .githooks/*_test.sh; do bash "$t" || exit 1; done'
    watch: null
    coverage: null
    mutation: null
    acceptance: null
    property: null
    approval: null
    contract: null
    test_glob: "{scripts,.githooks}/*_test.sh"
    exemplar:
      unit: scripts/check-speckit_test.sh
    helpers: []
---

# TDD Stack Profile

## Conventions to match

### Scala

- Unit specs live beside their module: `core/src/test/scala/org/galaxio/schemaregistry/**/*Spec.scala`, ScalaTest `AnyFlatSpec` + `Matchers` + `EitherValues`. They need no network and no Docker.
- The registry is replaced at the `Registry` port by `InMemoryRegistry`, never by mocking Schema Registry HTTP.
- Tests against a real registry live in `it/src/test/scala/`; one lazy Kafka and Schema Registry pair per JVM, every subject name prefixed with the suite's own prefix.
- End-to-end scenarios live in `plugin/src/sbt-test/schema-registry/<name>/`; their shared code is in `plugin/src/scripted-fixtures/`. They use the registry started by `scripts/registry.sh up`.

### Shell (`scripts/`, `.githooks/`)

- Hermetic bash suites create temporary directories under `mktemp -d` with `trap ... EXIT`; stubs stand in for `docker`.
- Exemplar to imitate: `scripts/check-speckit_test.sh`.

## Notes and constraints

- `single` is `null`: a `-z` filter that matches nothing exits 0, so whole suites are run through `file`, where `{file}` is a suite class name or a `*ClassName` glob.
- Under sbt 2 `test` reruns only what a change affects; a full run is `testFull`.
- `sbtSchemaRegistryPlugin/testOnly` and `testFull` cover `core` too, because the plugin aggregates it.
- No mutation testing tool (`mutation: null`): use deliberate mutants. No property-based testing library.

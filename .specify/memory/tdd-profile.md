---
detected_at: d887eca
ecosystems: [scala, shell]
default: scala
stacks:
  scala:
    cwd: .
    runner: sbt (ScalaTest)
    single: null
    file: 'sbt -batch "sbtSchemaRegistryPlugin/testOnly {file}"'
    suite: 'sbt -batch "sbtSchemaRegistryPlugin2_12/testOnly" "sbtSchemaRegistryPlugin/testOnly"'
    watch: null
    coverage: 'sbt -batch clean coverage "sbtSchemaRegistryPlugin/testOnly" "sbtSchemaRegistryPlugin/coverageReport" coverageOff'
    mutation: null
    acceptance: 'sbt -batch it/testOnly'
    property: null
    approval: null
    contract: null
    test_glob: "{plugin,it}/src/test/scala/**/*Spec.scala"
    exemplar:
      unit: plugin/src/test/scala/org/galaxio/avro/DownloaderSpec.scala
      acceptance: it/src/test/scala/org/galaxio/avro/DownloaderIntegrationSpec.scala
    helpers:
      - it/src/test/scala/org/galaxio/avro/SchemaRegistryContainerSuite.scala
  shell:
    cwd: .
    runner: bash
    single: null
    file: 'bash {file}'
    suite: 'bash scripts/check-speckit_test.sh && bash .githooks/post-checkout_test.sh && bash scripts/test-sbt-upgrade-parity-scope.sh'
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
verified: [file, suite, coverage, acceptance]
suite_baseline: green
suite_seconds: 30
---

# TDD Stack Profile

## Conventions to match

### Scala (`plugin/src/test/`, `it/src/test/`)

- Unit specs live under `plugin/src/test/scala/org/galaxio/avro/` as `*Spec.scala` using ScalaTest `AnyFlatSpec` + `Matchers` + `EitherValues`. Mock `SchemaRegistryClient` and `sbt.util.Logger` with `mockito-scala-scalatest` (`MockitoSugar`).
- Integration specs live under `it/src/test/scala/org/galaxio/avro/` as `*IntegrationSpec.scala` and mix in `SchemaRegistryContainerSuite` (`it/src/test/scala/org/galaxio/avro/SchemaRegistryContainerSuite.scala`), which boots one `ConfluentKafkaContainer` + `confluentinc/cp-schema-registry` Testcontainers pair per suite. Do not mock Schema Registry HTTP in integration tests.
- Scripted plugin end-to-end fixtures live under `plugin/src/sbt-test/schema-registry/<fixture>/` (using `.fixtures/RegistryFixture.scala` and `test` scripts).
- Exemplars to imitate: `plugin/src/test/scala/org/galaxio/avro/DownloaderSpec.scala` for unit tests and `it/src/test/scala/org/galaxio/avro/DownloaderIntegrationSpec.scala` for Testcontainers integration tests.

### Shell (`scripts/`, `.githooks/`)

- Hermetic bash test scripts (`scripts/check-speckit_test.sh`, `.githooks/post-checkout_test.sh`, `scripts/test-sbt-upgrade-parity-scope.sh`) create isolated temp repositories under `mktemp -d` with `trap ... EXIT` cleanup.
- Exemplar to imitate: `scripts/check-speckit_test.sh`.

## Notes and constraints

- **Why `single` is `null` (Scala):** `sbt -batch 'sbtSchemaRegistryPlugin/testOnly org.galaxio.avro.DownloaderSpec -- -z "download schema with specific version"'` ran 1 test, while `sbt -batch 'sbtSchemaRegistryPlugin/testOnly org.galaxio.avro.DownloaderSpec -- -z "nonexistent_test_xyz"'` exited `0` silently (`Total number of tests run: 0`, `No tests were executed.`). The loop must run whole suites via `file` (where `{file}` is a fully-qualified suite class or `*ClassName` glob, not a `.scala` path).
- **Why `testOnly` instead of `+test`:** `project/build.properties` pins `sbt.version=2.0.9`. Under sbt 2, `test` aliases `testQuick` and reads the disk cache (`+compile +test` ran 0 tests on `sbtSchemaRegistryPlugin2_12` and 57/258 on `sbtSchemaRegistryPlugin` while exiting `0`). Always use `sbtSchemaRegistryPlugin2_12/testOnly` and `sbtSchemaRegistryPlugin/testOnly`.
- **Full unit suite timing:** `sbt -batch "sbtSchemaRegistryPlugin2_12/testOnly" "sbtSchemaRegistryPlugin/testOnly"` ran 258 tests (20 suites) on Scala 2.12.21 and 258 tests (20 suites) on Scala 3.8.4 in 30s wall time, green at `d887eca`. For inner-loop speed on the Scala 3 axis only, `sbtSchemaRegistryPlugin/testOnly {file}` took 2s.
- **Coverage:** `sbt -batch clean coverage "sbtSchemaRegistryPlugin/testOnly" "sbtSchemaRegistryPlugin/coverageReport" coverageOff` measured `89.14%` statement / `91.18%` branch coverage on the Scala 3 axis in 50s wall time.
- **Integration and scripted e2e:** `sbt -batch it/testOnly` ran 41 tests across 8 suites against real Kafka + Schema Registry Testcontainers in 38s wall time (requires Docker; run `it2_12/testOnly` as well before release/PR for Scala 2.12 parity). The sbt `scripted` suite (`plugin/src/sbt-test/`) was not executed in this setup pass (`sbtSchemaRegistryPlugin2_12/scripted` and `sbtSchemaRegistryPlugin/scripted`).
- **Missing capabilities:** No mutation testing plugin (`mutation: null`; use deliberate-mutant spot checks) and no property-based testing library (`property: null`; ScalaCheck is not in `project/Dependencies.scala`). `watch`, `approval`, and `contract` are `null`.
- **Shell suite:** All 3 self-contained shell test scripts ran green (`check-speckit_test.sh`: 25 passed; `post-checkout_test.sh`: 16 passed; `test-sbt-upgrade-parity-scope.sh`: 13 checks).

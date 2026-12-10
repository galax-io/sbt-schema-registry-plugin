# How-to Guides

These task-focused guides help you solve specific real-world build and CI problems with `sbt-schema-registry-plugin`. They assume familiarity with sbt and Confluent Schema Registry; if you are starting from scratch, begin with [Tutorials](../tutorials/README.md).

## Synchronizing and discovering schemas

Use these guides when your build consumes schemas owned by upstream teams or stored in an existing registry:

- [How to keep build-time schemas synchronized from Schema Registry](pull-schemas-into-build.md) — configure pinned or `latest` subjects, regex patterns, transitive reference downloads, and `sourceGenerators` / `compile` hooks.
- [How to discover available subjects and compatibility levels](discover-registry-subjects.md) — inspect subjects, version ranges, and compatibility overrides directly from sbt.

## Publishing and securing registry access

Use these guides when your repository produces schemas or connects to a hardened Schema Registry deployment:

- [How to validate and publish Avro, Protobuf, and JSON schemas to Schema Registry](publish-and-validate-schemas.md) — declare registrations, load Protobuf/JSON provider dependencies, attach references, and gate CI on compatibility checks.
- [How to connect to an authenticated or TLS-protected Schema Registry](connect-secured-registry.md) — configure HTTP Basic auth, truststores, mutual TLS (mTLS), Confluent Cloud properties, and troubleshoot connection failures.

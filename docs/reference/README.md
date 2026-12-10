# Reference

This section provides the exact technical specifications for `sbt-schema-registry-plugin`, derived directly from the plugin source and build definitions. For step-by-step workflows, see the [How-to Guides](../how-to/README.md); for design rationale, see [Explanation](../explanation/README.md).

## Plugin API and configuration

- [sbt Keys Reference](sbt-keys.md) — every public sbt task and setting (`schemaRegistryDownload`, `schemaRegistryRegister`, `schemaRegistryTestCompatibility`, `schemaRegistryListSubjects`, and all configuration keys), their types, defaults, bounds, and behaviors.
- [Domain Types and Error Model Reference](domain-types.md) — public Scala types in `org.galaxio.avro` (`RegistrySubject`, `RegistryRegistration`, `SchemaType`, `SchemaReference`, `SchemaRegistryAuth`), result types, error ADTs, and core orchestration components.

## Compatibility, formats, and tooling

- [Compatibility, File Formats, and Development Reference](compatibility-and-formats.md) — supported sbt and Scala cross-build axes, Confluent dependencies, output filename layout, `.schema-versions.json` cache manifest schema, local test/formatting commands, and CI release workflow details.

# Publish schemas

## List what the build publishes

In `build.sbt`:

```scala
schemaRegistryUrls          := Seq("http://localhost:8081")
schemaRegistryRegistrations := {
  val schemas = baseDirectory.value / "src" / "main" / "avro"
  Seq(
    SchemaRegistration("orders-value", schemas / "order.avsc", Seq(SchemaReference("shop.Line", "shop-line"))),
    SchemaRegistration("shop-line", schemas / "line.avsc", Seq(SchemaReference("shop.Money", "shop-money", 3))),
  )
}
```

The type comes from the extension: `.avsc`, `.proto` or `.json`. For another one write `kind = Some(SchemaKind.Protobuf)`.

A reference has the name the schema uses and the subject that holds the referred schema:

| Format | Name |
|---|---|
| Avro | the full name of the type, `shop.Money` |
| Protobuf | the path of the import, `money.proto` |
| JSON Schema | the value of `$ref`, `money.json` |

- Without a version the subject is another entry of the list. It is registered first, and the reference gets its version.
- With a version it is a schema the registry already holds.

The order of the list does not matter. A cycle, a subject written twice or a version that is not given for a foreign subject fails the task before anything is sent.

## Check before you publish

```bash
sbt schemaRegistryValidate            # do the schemas parse
sbt schemaRegistryTestCompatibility   # would the registry accept them
sbt schemaRegistryRegister            # publish
```

None of the first two writes anything.

`schemaRegistryValidate` parses the schemas of the build. It asks the registry only for references with a version, so a list without them needs no registry. Protobuf and JSON Schema need the parsers of Confluent, in `project/plugins.sbt`:

```scala
libraryDependencies ++= Seq(
  "io.confluent" % "kafka-protobuf-provider"    % "8.4.1",
  "io.confluent" % "kafka-json-schema-provider" % "8.4.1",
)
```

The version is that of the Confluent client the plugin is built with. The task names it when a parser is missing.

`schemaRegistryTestCompatibility` compares each schema with the versions that the compatibility level of its subject names: the latest one, or all of them for a `_TRANSITIVE` level. A schema that refers to another entry of the list is checked against the version the registry holds that entry in, or against its latest version, with a warning, when the entry has changed. When the registry does not hold the entry at all, the schema is not checked and the task says so. When an entry cannot be checked itself, because what it refers to is not in the registry yet, the schemas that refer to it are checked against its latest version, with a warning.

## When a schema fails

A schema that the registry refuses is reported, the schemas that refer to it are not registered, the others are, and the task fails at the end. Run it again after the fix: a schema that the registry already holds keeps its version.

## Normalize

With `schemaRegistryNormalize := true` the registry normalizes a schema before it stores or compares it. One registration can decide for itself with `normalize = Some(false)`. Turning it on can give a Protobuf or JSON Schema subject a new version.

## Publish the schemas of the tests

The list without a configuration holds for `Compile` and for `Test`. To publish other schemas from the tests:

```scala
Test / schemaRegistryRegistrations := Seq(SchemaRegistration("orders-fixture-value", file("fixtures/order.avsc")))
```

`sbt Test/schemaRegistryRegister` publishes that list, and `sbt schemaRegistryRegister` the one of `Compile`.

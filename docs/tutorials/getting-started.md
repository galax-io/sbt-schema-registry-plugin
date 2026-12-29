# Getting started

You download one Avro schema from a local Schema Registry. You need Docker, sbt 2 and Java 17 or later.

## 1. Start a registry

Start Kafka and a Schema Registry on `http://localhost:8081`, for example with the [Confluent Platform Docker images](https://docs.confluent.io/platform/current/installation/docker/installation.html). In a clone of this repository `scripts/registry.sh up` does it.

## 2. Register a schema

```bash
curl -s -X POST http://localhost:8081/subjects/orders-value/versions \
  -H 'Content-Type: application/vnd.schemaregistry.v1+json' \
  -d '{"schema":"{\"type\":\"record\",\"name\":\"Order\",\"fields\":[{\"name\":\"id\",\"type\":\"string\"}]}"}'
```

## 3. Create the project

`project/build.properties`:

```properties
sbt.version=2.0.9
```

`project/plugins.sbt`:

```scala
resolvers += "Confluent" at "https://packages.confluent.io/maven/"

addSbtPlugin("org.galaxio" % "sbt-schema-registry-plugin" % "<plugin-version>")
```

`build.sbt`:

```scala
schemaRegistrySubjects := Seq(RegistrySubject.latest("orders-value"))
```

## 4. Download

```bash
sbt schemaRegistryDownload
```

The log ends with `1 schema files in .../schemas`. The folder holds `orders-value-1.avsc` and `.schema-registry`, the file in which the plugin remembers what it wrote.

Run the task again: the plugin asks the registry for the latest version and, because it has not changed, leaves the file as it is.

Next: [use the schemas in a build](../how-to/use-schemas-in-build.md).

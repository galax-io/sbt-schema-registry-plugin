# How to connect to a secured registry

## Basic authentication

Read the password from the environment, so that it is not committed:

```scala
schemaRegistryAuth := sys.env.get("SCHEMA_REGISTRY_USER").map { user =>
  SchemaRegistryAuth.BasicAuth(user, sys.env("SCHEMA_REGISTRY_PASSWORD"))
}
```

A login written in an address (`https://user:password@host`) is taken out of the address and sent the same way, unless `schemaRegistryAuth` is set. Percent-encode `/`, `?`, `#` and `%` in it, and a `:` in the user name. An `@` anywhere else in an address is written `%40`, and spaces around an address are dropped.

## A private certificate authority or a client certificate

```scala
schemaRegistryProperties := Map(
  "schema.registry.ssl.truststore.location" -> "/etc/ssl/certs/registry-ca.jks",
  "schema.registry.ssl.truststore.password" -> sys.env.getOrElse("TRUSTSTORE_PASSWORD", ""),
  "schema.registry.ssl.keystore.location"   -> "/etc/ssl/certs/client.jks",
  "schema.registry.ssl.keystore.password"   -> sys.env.getOrElse("KEYSTORE_PASSWORD", ""),
)
```

## Where TLS settings come from

Without `schemaRegistryAuth`, without a login in an address and without `schemaRegistryProperties`, the settings of the JVM apply (`-Djavax.net.ssl.*`). With any of them the Confluent client sets up TLS itself: the client certificate comes only from `schema.registry.ssl.keystore.*`, and without `schema.registry.ssl.truststore.*` the trust store is the one of the JVM.

## A certificate that names another host

The certificate has to name the host of the address. Such an address is refused, and in a list the next one is tried. If you cannot issue the right certificate, turn the check off:

```scala
schemaRegistryProperties += "schema.registry.ssl.endpoint.identification.algorithm" -> "none"
```

Without the check, anyone who can get between the build and the registry, and holds any certificate the client trusts, can read the password and replace schemas.

## OAuth

The build asks the token server for a token with its client id and secret, and sends the token to the registry:

```scala
schemaRegistryAuth := Some(
  SchemaRegistryAuth.OAuth(
    tokenEndpoint = "https://idp.example.com/oauth2/token",
    clientId = "build",
    clientSecret = sys.env("SCHEMA_REGISTRY_CLIENT_SECRET"),
  ),
)
```

`scope`, `logicalCluster` and `identityPoolId` are optional; Confluent Cloud needs the last two:

```scala
SchemaRegistryAuth.OAuth(
  tokenEndpoint,
  clientId,
  clientSecret,
  scope = Some("schema-registry"),
  logicalCluster = Some("lsrc-12345"),
  identityPoolId = Some("pool-abcd"),
)
```

The Kafka client asks for a token only at an address on its list `org.apache.kafka.sasl.oauthbearer.allowed.urls`. The
plugin adds the address of `tokenEndpoint` to that system property of the JVM of sbt, beside what is there, so no flag
is needed. The address is one `http` or `https` address: a server, an optional port and a path. A login in it is
refused, whether it stands before an `@` or a `%40`, and an `@` in the path is written as `%40`. The same holds for one
written in `schemaRegistryProperties`, unless an `OAuth` of `schemaRegistryAuth` takes its place.

## A bearer token you already have

```scala
schemaRegistryAuth := Some(SchemaRegistryAuth.BearerToken(sys.env("SCHEMA_REGISTRY_TOKEN")))
```

A login in an address cannot be used together with a bearer token or OAuth. Other settings of the Confluent client for authentication go to `schemaRegistryProperties`, under the names of the [Confluent client](https://docs.confluent.io/platform/current/schema-registry/sr-client-configs.html).

# How to connect to an authenticated or TLS-protected Schema Registry

Use this guide when your Confluent Schema Registry requires HTTP Basic authentication, custom TLS certificates, mutual TLS (mTLS), or Confluent Cloud client properties.

For key definitions, see the [sbt Keys Reference](../reference/sbt-keys.md).

## 1. Configure HTTP Basic authentication

Read credentials from environment variables in `build.sbt` so secrets are never committed to version control:

```sbt
import org.galaxio.avro.SchemaRegistryAuth

schemaRegistryUrl  := sys.env.getOrElse("SCHEMA_REGISTRY_URL", "http://localhost:8081")
schemaRegistryAuth := sys.env.get("SCHEMA_REGISTRY_USER").map { user =>
  SchemaRegistryAuth.BasicAuth(user, sys.env("SCHEMA_REGISTRY_PASSWORD"))
}
```

`BasicAuth` automatically sets `basic.auth.credentials.source=USER_INFO` and `basic.auth.user.info` on the underlying Confluent client. Its `toString` implementation masks the password as `***` so running `show schemaRegistryAuth` or printing settings does not expose secrets.

## 2. Configure TLS or mutual TLS (mTLS)

- **If the registry uses a well-known CA** already present in your JVM's default truststore, no extra properties are needed—use an `https://` `schemaRegistryUrl`.
- **If the registry uses a private CA or self-signed certificate**, pass a truststore via `schemaRegistryProperties`:

```sbt
schemaRegistryProperties := Map(
  "schema.registry.ssl.truststore.location" -> "/etc/ssl/certs/registry-ca.jks",
  "schema.registry.ssl.truststore.password" -> sys.env.getOrElse("TRUSTSTORE_PASSWORD", ""),
)
```

- **If the registry requires client certificates (mTLS)**, also provide `keystore` properties:

```sbt
schemaRegistryProperties ++= Map(
  "schema.registry.ssl.keystore.location" -> "/etc/ssl/certs/client.jks",
  "schema.registry.ssl.keystore.password" -> sys.env.getOrElse("KEYSTORE_PASSWORD", ""),
)
```

## 3. Configure Confluent Cloud or bearer-token properties

Pass Confluent client properties directly in `schemaRegistryProperties` (for example, `bearer.auth.logical.cluster` or OAuth/bearer settings supported by Confluent's `SchemaRegistryClientConfig`):

```sbt
schemaRegistryProperties ++= Map(
  "bearer.auth.logical.cluster" -> "lsrc-12345",
)
```

When `"bearer.auth.logical.cluster"` is set, the incremental download cache keeps separate entries per logical cluster even when `schemaRegistryUrl` shares the same endpoint host.

## 4. Leave retries to one side

`schemaRegistryDownload` retries by itself, so leave `max.retries` out of `schemaRegistryProperties`. If you do set it, lower `schemaRegistryRetries` too: the two numbers multiply.

```sbt
schemaRegistryProperties += "max.retries" -> "2"
schemaRegistryRetries    := 0
```

## Troubleshooting connection failures

- **HTTP 401 (`Unauthorized`):**
  1. Confirm credentials directly with `curl -u "$SCHEMA_REGISTRY_USER:$SCHEMA_REGISTRY_PASSWORD" "$SCHEMA_REGISTRY_URL/subjects"`.
  2. Verify the environment variables are exported in the shell running `sbt`.
  3. Confirm the registry uses HTTP Basic auth (`BASIC`) rather than token/mTLS auth; for non-Basic auth schemes, leave `schemaRegistryAuth := None` and supply the provider's properties in `schemaRegistryProperties`.
- **`SSLHandshakeException` / `PKIX path building failed`:** verify `schema.registry.ssl.truststore.location` points to a readable JKS/PKCS12 store containing the registry's issuing CA and that the password is correct.

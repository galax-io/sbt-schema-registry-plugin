# sbt keys

The plugin is enabled in every project. Its types, `RegistrySubject`, `SchemaRegistration`, `SchemaReference`, `SchemaKind`, `SchemaRegistryAuth` and `CompatibilityLevel`, need no import.

## Tasks

| Key | Type | What it does |
|---|---|---|
| `schemaRegistryDownload` | `Unit` | Downloads the schemas and everything they refer to. |
| `schemaRegistrySchemaFiles` | `Seq[File]` | The same, and returns the files of all needed schemas, sorted by name. |
| `schemaRegistryValidate` | `Unit` | Parses the registrations. Reads the registry only for references with a version. |
| `schemaRegistryTestCompatibility` | `Unit` | Asks the registry whether it would accept the registrations. |
| `schemaRegistryRegister` | `Unit` | Registers the schemas, a referred one before those that refer to it. |
| `schemaRegistryListSubjects` | `Unit` | Lists the subjects with their versions and levels. |
| `schemaRegistrySetCompatibility` | `Unit` | Writes the global level and then the levels of the subjects. |
| `schemaRegistryDelete` | input | `<subject> [<version>] [--permanent]`: deletes softly, or for good what is soft-deleted. Runs in the current project only. |

Only the two download tasks write files. Only `Register`, `SetCompatibility` and `Delete` write to the registry. See [look after a registry](../how-to/manage-registry.md).

## Compile and Test

All tasks and settings exist in `Compile` and in `Test`. A setting without a configuration holds for both, `Test /` overrides it, and `Test` inherits nothing from `Compile /`. A task without a configuration is that of `Compile`.

When both have one folder, the task of `Test` returns the files of `Compile` if all other settings are the same (the order of addresses and subjects does not count). Otherwise it fails and names `Test / schemaRegistryTargetFolder`. Two folders that differ only in the case of a letter are refused, because some systems take them for one.

## Settings

| Key | Type | Default | Meaning |
|---|---|---|---|
| `schemaRegistryUrls` | `Seq[String]` | `Seq("http://localhost:8081")` | Addresses of one registry, or of one context of it (`…/contexts/.dev`). An address that does not answer is skipped for the next one. |
| `schemaRegistrySubjects` | `Seq[RegistrySubject]` | empty | What to download. An empty list downloads nothing and warns. |
| `schemaRegistryTargetFolder` | `File` | `target.value / "schemas"`; for `Test`, `target.value / "test-schemas"` | Where the files are written. Another folder set without a configuration holds for both. |
| `schemaRegistryCleanup` | `Boolean` | `false` | Removes the files the plugin wrote for schemas that are no longer needed. |
| `schemaRegistryTimeout` | `FiniteDuration` | `60.seconds` | How long one request may take, with all its retries. |
| `schemaRegistryRetries` | `Int` | `3` | How often a failure that may pass is tried again, 0 to 10. |
| `schemaRegistryParallelism` | `Int` | `4` | How many schemas are read at once, 1 to 32. |
| `schemaRegistryAuth` | `Option[SchemaRegistryAuth]` | `None` | `BasicAuth(user, password)`, `BearerToken(token)` or `OAuth(tokenEndpoint, clientId, clientSecret)`, see [connect to a secured registry](../how-to/connect-secured-registry.md). |
| `schemaRegistryProperties` | `Map[String, String]` | empty | Settings of the Confluent client. |
| `schemaRegistryRegistrations` | `Seq[SchemaRegistration]` | empty | What to publish. An empty list publishes nothing and warns. |
| `schemaRegistryNormalize` | `Boolean` | `false` | The registry normalizes the schemas it is given. |
| `schemaRegistrySubjectFilter` | `Option[String]` | `None` | Lists only the subjects whose name holds this, in any case of letters. |
| `schemaRegistryCompatibility` | `Map[String, CompatibilityLevel]` | empty | The level of each of these subjects. |
| `schemaRegistryGlobalCompatibility` | `Option[CompatibilityLevel]` | `None` | The level of the registry, or of the context of its address. |

Every setting is checked before the first request.

## Subjects

| Form | Downloads |
|---|---|
| `RegistrySubject.pinned(name, version)` | that version |
| `RegistrySubject.latest(name)` | the latest version |
| `RegistrySubject.matching(regex)` | the latest version of every subject whose whole name matches |

A subject that is also listed by name is not downloaded again because a pattern matches it. A pattern that matches nothing is a warning. A name cannot be empty, `.` or `..`, and cannot contain `/`, `\` or a control character.

## Registrations

`SchemaRegistration(subject, file, references, kind, normalize)`:

| Field | Default | Meaning |
|---|---|---|
| `subject` | | the subject to publish under |
| `file` | | the schema |
| `references` | empty | `SchemaReference(name, subject)` for another registration of the list, `SchemaReference(name, subject, version)` for a schema the registry holds |
| `kind` | by the extension | `Some(SchemaKind.Avro)`, `Protobuf` or `Json` |
| `normalize` | `schemaRegistryNormalize` | for this schema only |

## Retries and time limits

Network failures, `429` and `5xx` answers are tried again after 100 ms, then after twice as long, as long as the pause fits into `schemaRegistryTimeout`. Other answers are not tried again. A write that failed this way (a registration, a level or a deletion) is looked up first and sent again only when the registry has not done it and `schemaRegistryTimeout` has not passed. A write that ran out of time may still have been done. The retries of the Confluent client are turned off: `max.retries` in `schemaRegistryProperties` has no effect. A shorter `http.connect.timeout.ms` or `http.read.timeout.ms` there is used.

## Secrets

Passwords, tokens, client secrets and the values of properties whose names say they hold a secret are replaced with `***` in the messages of the plugin.

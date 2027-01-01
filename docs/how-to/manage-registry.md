# How to look after a registry

These tasks work on the registry at `schemaRegistryUrls`, with the authentication, the timeout and the retries of the build.

## List the subjects

```bash
sbt schemaRegistryListSubjects
```

```text
Found 2 subject(s):
  orders-value    (versions: 1..3, compat: FULL)
  payments-value  (versions: 1, compat: (default))
```

`(default)` means that the subject has no level of its own, `(unknown)` that its level could not be read; a warning then says why. A part of a name narrows the list, in any case of its letters:

```scala
schemaRegistrySubjectFilter := Some("orders")
```

The task asks for the names once and then twice for every subject it shows, `schemaRegistryParallelism` of them at once.

## Set compatibility levels

```scala
schemaRegistryCompatibility       := Map("orders-value" -> CompatibilityLevel.Full)
schemaRegistryGlobalCompatibility := Some(CompatibilityLevel.Backward)
```

```bash
sbt schemaRegistrySetCompatibility
```

The global level is written first, then the levels of the subjects. A subject does not have to be registered yet, so its level can be in place before its first version. A level that the registry refuses is reported, the others are written, and the task fails at the end.

No other task writes a level: a registration leaves them as they are. The task never removes a level, so a subject that you take out of the map keeps the one it has.

The levels are `Backward`, `BackwardTransitive`, `Forward`, `ForwardTransitive`, `Full`, `FullTransitive` and `None`.

## Delete a subject or a version

```bash
sbt "schemaRegistryDelete orders-value"               # the subject, softly
sbt "schemaRegistryDelete orders-value --permanent"   # then for good
sbt "schemaRegistryDelete orders-value 2"             # one version, softly
sbt "schemaRegistryDelete orders-value 2 --permanent"
```

A soft deletion hides the schema, and the registry keeps it. A deletion for good works only on what is soft-deleted, so it takes two commands. The task asks no question: it deletes what you name, and it takes no pattern.

The registry refuses to delete a schema that another one refers to. Delete the referring one first.

The task reads the versions before it deletes, so the login needs the right to read the subject too.

The command runs in the current project only, so from the root of a build with several projects it runs once, with the settings of the root.

## Work inside a context

A [context](https://docs.confluent.io/platform/current/schema-registry/fundamentals/index.html) is a named part of a registry with its own subjects. Put it at the end of the address:

```scala
schemaRegistryUrls := Seq("https://registry.example.com/contexts/.dev")
```

Every task then works inside that context, and subjects have their plain names: `RegistrySubject.matching("orders-.*")` finds `orders-value` of the context. The global level of such a build is the level of the context. All addresses of the list must name the same context.

Without a context in the address, a subject of a context is listed and matched by its full name, `:.dev:orders-value`.

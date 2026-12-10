# How to discover available subjects and compatibility levels

Use this guide when onboarding a new service or auditing a Schema Registry to inspect existing subject names, version ranges, and compatibility overrides directly from sbt.

For key signatures, see the [sbt Keys Reference](../reference/sbt-keys.md).

## 1. Point sbt at the registry

Ensure `schemaRegistryUrl` (and `schemaRegistryAuth` / `schemaRegistryProperties`, if required) is configured in `build.sbt` or passed inline in an sbt session.

## 2. List all subjects or filter by substring

- **To list every subject in the registry**, run:

```bash
sbt schemaRegistryListSubjects
```

Example output:

```text
[info] Found 2 subject(s):
[info]   order-value                               (versions: 1..3, compat: (default))
[info]   user-value                                (versions: 1..5, compat: BACKWARD)
```

- **To narrow large registries** with a case-insensitive substring filter before per-subject metadata is fetched, set `schemaRegistrySubjectFilter` for that command:

```bash
sbt 'set schemaRegistrySubjectFilter := Some("order")' schemaRegistryListSubjects
```

- **To speed up inspection on large registries**, increase `schemaRegistryParallelism` (between `1` and `32`, default `4`).

## 3. Interpret the output and update your build

- **`versions`**: `none` means no versions exist; `v` means a single version; `first..last` shows the lowest and highest version numbers.
- **`compat`**: shows the subject-level compatibility override if set, or `(default)` when the registry's global default applies (or when compatibility lookup is denied/unavailable—this never fails the task).

Copy the subjects you need into `schemaRegistrySubjects` (pinned or `latest`) or write a matching regex in `schemaRegistrySubjectPatterns`. See [How to keep build-time schemas synchronized from Schema Registry](pull-schemas-into-build.md).

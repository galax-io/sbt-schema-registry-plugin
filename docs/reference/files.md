# Files of the target folder

| File | Content |
|---|---|
| `<subject>-<version>.avsc` | an Avro schema |
| `<subject>-<version>.proto` | a Protobuf schema |
| `<subject>-<version>.json` | a JSON Schema |
| `.schema-registry` | the plugin's list of the files: registry, subject, version, type, SHA-256, references and whether the plugin wrote the file |

## What the plugin does to files

- It writes a file only when it is missing or its content differs from the schema.
- A file it did not write, with the same content, is left as it is. One with other content stops the download, and nothing is changed.
- A link or a directory in the place of a file stops the download.
- Two names that would be one file on a file system that ignores case stop the download.
- With `schemaRegistryCleanup`, it removes a file it wrote that is no longer needed. A file changed since is kept, with a warning.
- When a read fails, the folder is left as it was.

If `.schema-registry` is deleted or cannot be read, the plugin treats every file as not its own.

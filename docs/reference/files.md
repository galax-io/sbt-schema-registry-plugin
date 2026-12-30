# Files of the target folder

| File | Content |
|---|---|
| `<subject>-<version>.avsc` | an Avro schema |
| `<subject>-<version>.proto` | a Protobuf schema |
| `<subject>-<version>.json` | a JSON Schema |
| `.schema-registry` | the plugin's list of the files: registry, subject, version, type, SHA-256, references and whether the plugin wrote the file |

`<subject>` is the name of the subject, written so that Windows accepts it:

| In the name | In the file name | Example |
|---|---|---|
| any of `< > : " \| ? *` | `_xXX`, the code of the character | `a:b` gives `a_x3Ab-1.avsc` |
| `_` that would read as the start of a code the plugin writes: before `x` or `X` and the code of one of the characters above, of `_` or of the first letter of a device | `_x5F` | `a_x3Ab` gives `a_x5Fx3Ab-1.avsc`, `linux_x86` is not changed |
| a start that would make the file a Windows device (`con`, `prn`, `aux`, `nul`, `com1` to `com9`, `lpt1` to `lpt9`, `¹²³` too, before a dot) | the first character as `_xXX` | `con.x` gives `_x63on.x-1.avsc` |

Other names are not changed, and different names give different files.

## What the plugin does to files

- It writes a file only when it is missing or its content differs from the schema.
- A file it did not write, with the same content, is left as it is. One with other content stops the download, and nothing is changed.
- A link or a directory in the place of a file stops the download.
- Two names that would be one file on a file system that ignores case stop the download.
- With `schemaRegistryCleanup`, it removes a file it wrote that is no longer needed. A file changed since is kept, with a warning.
- When a read fails, the folder is left as it was.

If `.schema-registry` is deleted or cannot be read, the plugin treats every file as not its own.

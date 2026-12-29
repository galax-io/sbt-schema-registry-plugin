# How a download works

The plugin is one artifact with two layers. The keys of sbt only turn settings into a call. The logic is free of sbt: it reads the registry through one interface, follows references and keeps the folder.

1. The latest versions are read first: those listed with `latest` and those a `matching` pattern finds.
2. Then the pinned versions and the references of everything read, level by level. A version needed twice is read once.
3. A pinned version or a reference whose file is unchanged is not read: `.schema-registry` says what it holds and what it refers to. A file written from another registry does not count.
4. Only when everything is read are the files checked and written, so a failed read changes nothing.

A registry is its addresses, in any order and without logins, and the Confluent Cloud logical cluster when one is named.

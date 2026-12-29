#!/usr/bin/env bash
# check-artifact.sh — checks what a publish of the whole build wrote into a Maven repository folder: the
# plugin and nothing else, with no dependency on the unpublished core, Kafka or Gatling, with
# scala3-library left to sbt, and with the classes and TASTy of the core inside the jar.
#
# Usage: scripts/check-artifact.sh <repository-folder>

set -euo pipefail

plugin=sbt-schema-registry-plugin_sbt2_3
core_entries=(org/galaxio/schemaregistry/RegistrySubject.class org/galaxio/schemaregistry/RegistrySubject.tasty)

fail() {
  echo "check-artifact: $*" >&2
  exit 1
}

element() {
  { grep -o "<$1>[^<]*</$1>" <<<"$2" || true; } | sed -n '1s/<[^>]*>//gp'
}

if [ "$#" -ne 1 ] || [ ! -d "$1" ]; then
  echo "usage: ${0##*/} <repository-folder>" >&2
  exit 2
fi

poms=()
while IFS= read -r found; do poms+=("$found"); done < <(find "$1" -name '*.pom' | sort)
[ "${#poms[@]}" -eq 1 ] || fail "expected one artifact in $1, found ${#poms[@]}: ${poms[*]:-}"
pom="${poms[0]}"
flat="$(tr -d '\n' <"$pom")"

name="$(element artifactId "${flat%%<dependencies>*}")"
[ "$name" = "$plugin" ] || fail "expected $plugin, found $name"

while IFS= read -r block; do
  group="$(element groupId "$block")"
  artifact="$(element artifactId "$block")"
  scope="$(element scope "$block")"
  case "$group:$artifact" in
    *:sbt-schema-registry-plugin-core* | org.apache.kafka:* | io.gatling*:*) fail "the POM depends on $group:$artifact" ;;
    org.scala-lang:scala3-library_3)
      [ "$scope" = provided ] || fail "the POM depends on $group:$artifact at ${scope:-compile} scope"
      ;;
  esac
done < <(sed 's|</dependency>|&\n|g' <<<"$flat" | sed -n 's|.*<dependency>\(.*\)</dependency>.*|\1|p')

jar="${pom%.pom}.jar"
[ -f "$jar" ] || fail "no jar beside $pom"
entries="$(unzip -Z1 "$jar")"
for entry in "${core_entries[@]}"; do
  grep -qxF "$entry" <<<"$entries" || fail "$jar has no $entry"
done

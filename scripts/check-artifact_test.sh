#!/usr/bin/env bash
# check-artifact_test.sh — hermetic test of scripts/check-artifact.sh on fake Maven repository folders.
#
# Usage: scripts/check-artifact_test.sh

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SCRIPT="$ROOT_DIR/scripts/check-artifact.sh"
WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT

PLUGIN=sbt-schema-registry-plugin_sbt2_3
CLASSES=(org/galaxio/schemaregistry/RegistrySubject.class org/galaxio/schemaregistry/RegistrySubject.tasty)
failures=0

dependency() {
  local scope=""
  [ -z "${3:-}" ] || scope="<scope>$3</scope>"
  printf '    <dependency>\n      <groupId>%s</groupId>\n      <artifactId>%s</artifactId>\n      <version>1</version>\n      %s\n    </dependency>\n' \
    "$1" "$2" "$scope"
}

GOOD_DEPENDENCIES="$(
  dependency org.scala-sbt sbt provided
  dependency org.scala-lang scala3-library_3 provided
  dependency io.confluent kafka-schema-registry-client
)"

# publish REPO ARTIFACT DEPENDENCIES [jar entries...]
publish() {
  local repo="$1" artifact="$2" dependencies="$3" dir entry staging
  shift 3
  dir="$repo/org/galaxio/$artifact/2.0.0"
  mkdir -p "$dir"
  printf '<project>\n  <groupId>org.galaxio</groupId>\n  <artifactId>%s</artifactId>\n  <dependencies>\n%s\n  </dependencies>\n</project>\n' \
    "$artifact" "$dependencies" >"$dir/$artifact-2.0.0.pom"
  [ "$#" -gt 0 ] || return 0
  staging="$(mktemp -d "$WORK_DIR/jar.XXXXXX")"
  for entry in "$@"; do
    mkdir -p "$staging/$(dirname "$entry")"
    : >"$staging/$entry"
  done
  (cd "$staging" && zip -qr "$dir/$artifact-2.0.0.jar" .)
}

# run NAME STATUS MESSAGE REPO
run() {
  local name="$1" expected="$2" message="$3" repo="$4" status=0 output
  output="$(bash "$SCRIPT" "$repo" 2>&1)" || status=$?
  if [ "$status" -ne "$expected" ] || { [ -n "$message" ] && ! grep -qF -- "$message" <<<"$output"; }; then
    echo "FAIL [$name]: expected status $expected and '$message', got $status: $output" >&2
    failures=$((failures + 1))
    return
  fi
  echo "ok   [$name]"
}

repo="$WORK_DIR/good"
publish "$repo" "$PLUGIN" "$GOOD_DEPENDENCIES" "${CLASSES[@]}"
run "the plugin alone, with the core inside" 0 "" "$repo"

mkdir -p "$WORK_DIR/empty"
run "nothing published" 1 "expected one artifact" "$WORK_DIR/empty"

repo="$WORK_DIR/second"
publish "$repo" "$PLUGIN" "$GOOD_DEPENDENCIES" "${CLASSES[@]}"
publish "$repo" sbt-schema-registry-plugin-core_3 "" "${CLASSES[@]}"
run "a second artifact" 1 "expected one artifact" "$repo"

repo="$WORK_DIR/renamed"
publish "$repo" sbt-schema-registry-plugin_2.12_1.0 "$GOOD_DEPENDENCIES" "${CLASSES[@]}"
run "another artifact name" 1 "expected $PLUGIN" "$repo"

forbidden() {
  local name="$1" group="$2" artifact="$3" scope="$4" repo="$WORK_DIR/forbidden-$2-$3"
  publish "$repo" "$PLUGIN" "$GOOD_DEPENDENCIES
$(dependency "$group" "$artifact" "$scope")" "${CLASSES[@]}"
  run "$name" 1 "$group:$artifact" "$repo"
}

forbidden "a dependency on the unpublished core" org.galaxio sbt-schema-registry-plugin-core_3 ""
forbidden "a dependency on Kafka" org.apache.kafka kafka-clients ""
forbidden "a dependency on Gatling" io.gatling gatling-core provided

repo="$WORK_DIR/library"
publish "$repo" "$PLUGIN" "$(dependency org.scala-lang scala3-library_3)" "${CLASSES[@]}"
run "scala3-library at compile scope" 1 "scala3-library_3" "$repo"

repo="$WORK_DIR/no-class"
publish "$repo" "$PLUGIN" "$GOOD_DEPENDENCIES" "${CLASSES[1]}"
run "a jar without the classes of the core" 1 "${CLASSES[0]}" "$repo"

repo="$WORK_DIR/no-tasty"
publish "$repo" "$PLUGIN" "$GOOD_DEPENDENCIES" "${CLASSES[0]}"
run "a jar without the TASTy of the core" 1 "${CLASSES[1]}" "$repo"

repo="$WORK_DIR/no-jar"
publish "$repo" "$PLUGIN" "$GOOD_DEPENDENCIES"
run "no jar" 1 "no jar" "$repo"

[ "$failures" -eq 0 ] || exit 1
echo "all checks passed"

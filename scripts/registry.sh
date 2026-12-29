#!/usr/bin/env bash
# registry.sh — starts and stops the Kafka and Schema Registry of it/compose.yaml for the end-to-end
# scenarios, with the images of the client's version in project/Dependencies.scala.
#
# Usage: scripts/registry.sh up|down

set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

case "${1:-}" in
  up) action=(up -d --wait) ;;
  down) action=(down -v) ;;
  *)
    echo "usage: ${0##*/} up|down" >&2
    exit 2
    ;;
esac

version="$(sed -n 's/^[[:space:]]*val schReqClient[[:space:]]*=[[:space:]]*"\([^"]*\)".*/\1/p' "$root/project/Dependencies.scala")"
[ -n "$version" ] || {
  echo "registry.sh: project/Dependencies.scala names no schReqClient version" >&2
  exit 1
}

CONFLUENT_VERSION="$version" exec docker compose -f "$root/it/compose.yaml" "${action[@]}"

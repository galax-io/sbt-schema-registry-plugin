#!/usr/bin/env bash
# registry_test.sh — hermetic test of scripts/registry.sh: a stub docker records how it was called.
#
# Usage: scripts/registry_test.sh

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT

failures=0

check() {
  local name="$1" expected="$2" actual="$3"
  if [ "$actual" = "$expected" ]; then
    echo "ok   [$name]"
  else
    echo "FAIL [$name]: expected '$expected', got '$actual'" >&2
    failures=$((failures + 1))
  fi
}

repo="$WORK_DIR/repo"
mkdir -p "$repo/scripts" "$repo/project" "$repo/it" "$WORK_DIR/bin"
[ -f "$ROOT_DIR/scripts/registry.sh" ] && cp "$ROOT_DIR/scripts/registry.sh" "$repo/scripts/"
: >"$repo/it/compose.yaml"
printf '    val schReqClient   = "9.8.7"\n    val scalatest      = "3.2.20"\n' >"$repo/project/Dependencies.scala"
cat >"$WORK_DIR/bin/docker" <<'STUB'
#!/usr/bin/env bash
echo "CONFLUENT_VERSION=${CONFLUENT_VERSION:-unset} $*" >>"$DOCKER_LOG"
STUB
chmod +x "$WORK_DIR/bin/docker"

run() {
  : >"$WORK_DIR/docker.log"
  status=0
  (cd "$WORK_DIR" && PATH="$WORK_DIR/bin:$PATH" DOCKER_LOG="$WORK_DIR/docker.log" bash "$repo/scripts/registry.sh" "$@") \
    >"$WORK_DIR/out" 2>&1 || status=$?
}

run up
check "up succeeds" 0 "$status"
check "up starts the stack of the client's version and waits for it" \
  "CONFLUENT_VERSION=9.8.7 compose -f $repo/it/compose.yaml up -d --wait" "$(cat "$WORK_DIR/docker.log")"

run down
check "down succeeds" 0 "$status"
check "down removes the stack and its volumes" \
  "CONFLUENT_VERSION=9.8.7 compose -f $repo/it/compose.yaml down -v" "$(cat "$WORK_DIR/docker.log")"

run restart
check "an unknown command fails" 2 "$status"
check "an unknown command does not call docker" "" "$(cat "$WORK_DIR/docker.log")"

printf '    val scalatest = "3.2.20"\n' >"$repo/project/Dependencies.scala"
run up
check "up without a client version fails" 1 "$status"
check "up without a client version does not call docker" "" "$(cat "$WORK_DIR/docker.log")"

[ "$failures" -eq 0 ] || exit 1
echo "all checks passed"

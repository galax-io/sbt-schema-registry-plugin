#!/usr/bin/env bash
# release_workflow_test.sh — what .github/workflows/release.yml makes of a tag: the range and the options of its
# release notes, and the pre-release mark of its GitHub Release (BCKLG-1185). Hermetic: the script of the step is
# run in a throwaway repository.
# shellcheck disable=SC2016 # the patterns hold the text of a workflow, `${{ }}` as written there
set -euo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
WORKFLOW="$ROOT/.github/workflows/release.yml"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
export GIT_AUTHOR_NAME=t GIT_AUTHOR_EMAIL=t@example.invalid GIT_COMMITTER_NAME=t GIT_COMMITTER_EMAIL=t@example.invalid
export GIT_CONFIG_GLOBAL=/dev/null

fails=0
check() { # name, expected, actual
  if [ "$2" = "$3" ]; then
    echo "ok   $1"
  else
    echo "FAIL $1: expected '$2', got '$3'" >&2
    fails=1
  fi
}

prep="$work/prep.sh"
awk '/- name: Validate tag/ { step = 1 } step && /run: \|/ { body = 1; next } body && /^      - / { exit } body { sub(/^          /, ""); print }' \
  "$WORKFLOW" >"$prep"
[ -s "$prep" ] || {
  echo "FAIL no script in the step that reads the tag" >&2
  exit 1
}

git init -q -b main "$work/repo"
cd "$work/repo"
tagged() {
  git commit -qm "feat: $1" --allow-empty
  git tag "$1"
}
tagged v1.0.0
tagged v2.0.0-M1
tagged v2.0.0-M2
tagged v2.0.0
tagged v2.1.0
git update-ref refs/remotes/origin/main HEAD

args() { # tag -> the arguments the step gives to git-cliff
  : >"$work/out"
  GITHUB_REF_NAME=$1 GITHUB_OUTPUT="$work/out" bash "$prep"
  sed -n 's/^cliff_args=//p' "$work/out"
}

check "the first pre-release: from the last release" "v1.0.0..v2.0.0-M1 --strip header" "$(args v2.0.0-M1)"
check "a later pre-release: from the last release too" "v1.0.0..v2.0.0-M2 --strip header" "$(args v2.0.0-M2)"
check "the release: everything its pre-releases held, their tags passed over" "--ignore-tags=-M v1.0.0..v2.0.0 --strip header" "$(args v2.0.0)"
check "the release after it: from it" "--ignore-tags=-M v2.0.0..v2.1.0 --strip header" "$(args v2.1.0)"
git checkout -q -b side
tagged v9.0.0-M1
git update-ref refs/remotes/origin/feat/side HEAD
git checkout -q main
check "a tag off main and the release branches is refused" 1 "$(
  GITHUB_REF_NAME=v9.0.0-M1 GITHUB_OUTPUT="$work/out" bash "$prep" >/dev/null 2>&1
  echo $?
)"
git checkout -q -b maintenance
tagged v2.1.1
git update-ref refs/remotes/origin/release/2.1.0 HEAD
git checkout -q main
check "a tag on a release branch is accepted" "v2.1.0..v2.1.1" "$(args v2.1.1 | grep -o 'v2[^ ]*')"
check "git-cliff is given the arguments of the step" "          args: \${{ steps.prep.outputs.cliff_args }}" \
  "$(grep -E '^ +args:' "$WORKFLOW" || true)"
check "nothing makes a release the latest one against the pre-release mark" "" "$(grep -E '^ +make_latest:' "$WORKFLOW" || true)"
check "a tag of a pre-release is marked as one on GitHub" "          prerelease: \${{ contains(github.ref_name, '-M') }}" \
  "$(grep -E '^ +prerelease:' "$WORKFLOW" || true)"

exit "$fails"

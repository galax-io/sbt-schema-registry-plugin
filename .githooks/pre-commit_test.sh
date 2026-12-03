#!/usr/bin/env bash
#
# pre-commit_test.sh — tests for what pre-commit does with an unformatted file of a commit.
#
# Hermetic: a repository in a temp directory, and stubs of shfmt and sbt whose one rule is "no two spaces in a row".
# The hook runs as git runs it, through `git commit` with core.hooksPath.

set -uo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

pass=0
fail=0
check() {
  if [ "$2" = "$3" ]; then
    printf '  ✓ %s\n' "$1"
    pass=$((pass + 1))
  else
    printf '  ✗ %s\n     expected [%s], got [%s]\n' "$1" "$3" "$2"
    fail=$((fail + 1))
  fi
}

mkdir -p "$tmp/bin" "$tmp/repo/.githooks" "$tmp/repo/nested"
# shfmt -i 2 -ci [-w] <file>: prints the formatted file, or writes it; a file that says SYNTAX cannot be parsed
cat >"$tmp/bin/shfmt" <<'STUB'
#!/usr/bin/env bash
file="${!#}"
grep -q SYNTAX "$file" && exit 1
out="$(sed 's/  */ /g' "$file")"
case " $* " in *' -w '*) printf '%s\n' "$out" >"$file" ;; *) printf '%s\n' "$out" ;; esac
STUB
# sbt -batch <command>, run in a build's directory: scalafmtCheckAll and scalafmtSbtCheck pass when no .scala or .sbt
# file of the build has two spaces in a row (a nested build's files are its own); scalafmtOnly <files> squeezes them.
# It logs each call in $SBT_LOG. A file that says SYNTAX cannot be formatted.
cat >"$tmp/bin/sbt" <<'STUB'
#!/usr/bin/env bash
# As sbt 2 without --server: its thin client reads several commands as one, and fails.
server=0
args=()
for a in "$@"; do
  case "$a" in
    --server) server=1 ;;
    *) args+=("$a") ;;
  esac
done
set -- ${args[@]+"${args[@]}"}
if [ "$server" = 0 ] && [ "$1" = -batch ] && [ "$#" -gt 2 ]; then exit 1; fi
echo "$PWD|$*" >>"$SBT_LOG"
cmd="$2"
if [ "${cmd%% *}" = scalafmtOnly ]; then
  for f in ${cmd#scalafmtOnly }; do grep -q SYNTAX "$f" && exit 1; done
  for f in ${cmd#scalafmtOnly }; do sed 's/  */ /g' "$f" >"$f.tmp" && mv "$f.tmp" "$f"; done
  exit 0
fi
nested="$(find . -mindepth 2 -name build.sbt -not -path './.git/*' -exec dirname {} \;)"
bad=0
while IFS= read -r f; do
  skip=0
  for n in $nested; do case "$f" in "$n"/*) skip=1 ;; esac; done
  if [ "$skip" = 0 ] && grep -q '  ' "$f"; then bad=1; fi
done < <(find . -path ./.git -prune -o \( -name '*.scala' -o -name '*.sbt' \) -print)
exit "$bad"
STUB
chmod +x "$tmp/bin/shfmt" "$tmp/bin/sbt"
cp "$here/pre-commit" "$here/format-check" "$tmp/repo/.githooks/"
chmod +x "$tmp/repo/.githooks/"*
export PATH="$tmp/bin:$PATH" GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_SYSTEM=/dev/null SBT_LOG="$tmp/sbt.log"
cd "$tmp/repo" || exit 1
git init -q
git config user.email t@t
git config user.name t
echo 'one two' >kept.sh
echo 'one two' >other.sh
echo 'object Kept' >Kept.scala
echo 'name := "root"' >build.sbt
echo 'version = "3.11.5"' >.scalafmt.conf
echo 'object Nested' >nested/Nested.scala
echo 'name := "nested"' >nested/build.sbt
echo 'version = "3.11.5"' >nested/.scalafmt.conf
git add kept.sh other.sh Kept.scala build.sbt .scalafmt.conf nested
git commit -qm base
git config core.hooksPath .githooks

commit() { # <git commit args...> -> exit code in $rc, output in $tmp/out
  rc=0
  git commit -qm c "$@" >"$tmp/out" 2>&1 || rc=$?
}
reset() {
  git reset -q --hard
  git clean -fdq -e .githooks
}
tracked_changes() { git status --short --untracked-files=no | tr -d '\n'; }

echo "pre-commit:"

printf 'a   b\n' >bad.sh
printf 'c   d\n' >'bad one.sh'
git add bad.sh 'bad one.sh'
commit
check "unformatted files: committed" "$rc" 0
check "unformatted shell: formatted in the commit" "$(git show HEAD:bad.sh 2>/dev/null)" 'a b'
check "unformatted shell, a space in its name: formatted in the commit" "$(git show 'HEAD:bad one.sh' 2>/dev/null)" 'c d'
check "unformatted files: the working copy is the commit" "$(tracked_changes)" ""
check "unformatted files: said which it formatted" "$(grep -c 'bad.sh' "$tmp/out")" 1
reset

printf 'x y\n' >good.sh
git add good.sh
commit
check "formatted file: committed" "$rc" 0
check "formatted file: nothing said" "$(cat "$tmp/out")" ""
reset

printf 'p   q\n' >part.sh
git add part.sh
printf 'p   q\nnot staged\n' >part.sh
commit
check "unformatted file staged in part: refused" "$rc" 1
check "unformatted file staged in part: named" "$(grep -c 'part.sh' "$tmp/out")" 1
check "unformatted file staged in part: the index is untouched" "$(git show :part.sh)" 'p   q'
check "unformatted file staged in part: the working copy is untouched" "$(cat part.sh)" "$(printf 'p   q\nnot staged')"
reset

printf 'p q\n' >part-good.sh
git add part-good.sh
printf 'p q\nnot   staged\n' >part-good.sh
commit
check "formatted file staged in part: committed as staged" "$rc:$(git show HEAD:part-good.sh 2>/dev/null)" '0:p q'
reset

printf 'one   three\n' >kept.sh
commit -a
check "commit -a: formatted in the commit" "$rc:$(git show HEAD:kept.sh)" '0:one three'
check "commit -a: the index and the working copy are the commit" "$(tracked_changes)" ""
reset

# `git commit <path>` commits from an index of its own: what the hook adds there never reaches the repository's index.
printf 'one   four\n' >kept.sh
commit kept.sh
check "commit <path> of an unformatted file: refused" "$rc" 1
check "commit <path> of an unformatted file: the working copy is untouched" "$(cat kept.sh)" 'one   four'
reset

printf 'SYNTAX   x\n' >broken.sh
git add broken.sh
commit
check "file the formatter cannot read: refused" "$rc" 1
reset

printf 'a   b\n' >only.sh
git add only.sh
rc=0
bash .githooks/format-check --all >/dev/null 2>&1 || rc=$?
check "format-check --all, as CI runs it: refuses" "$rc" 1
check "format-check --all, as CI runs it: changes nothing" "$(cat only.sh)" 'a   b'
reset

# Scala: the build of a file is the nearest directory with a .scalafmt.conf and a build.sbt; nested/ is a build of its own.
printf 'object   Kept\n' >Kept.scala
printf 'name   := "root"\n' >build.sbt
printf 'o   p\n' >other.sh
git add Kept.scala build.sbt
: >"$SBT_LOG"
commit
check "unformatted Scala and sbt: committed" "$rc" 0
check "unformatted Scala: formatted in the commit" "$(git show HEAD:Kept.scala)" 'object Kept'
check "unformatted sbt: formatted in the commit" "$(git show HEAD:build.sbt)" 'name := "root"'
check "a change not staged stays out of the commit" "$(git show :other.sh)" 'one two'
check "a change not staged stays in the working copy" "$(cat other.sh)" 'o   p'
check "Scala: only the staged files go to scalafmtOnly" "$(grep -c 'scalafmtOnly.*Kept.scala.*build.sbt$' "$SBT_LOG")" 1
reset

printf 'object Good\n' >Kept.scala
git add Kept.scala
commit
check "formatted Scala: committed" "$rc" 0
check "formatted Scala: nothing said" "$(cat "$tmp/out")" ""
reset

printf 'object   Part\n' >Part.scala
git add Part.scala
printf 'object   Part\n// not staged\n' >Part.scala
commit
check "unformatted Scala staged in part: refused" "$rc" 1
check "unformatted Scala staged in part: named" "$(grep -c 'Part.scala' "$tmp/out")" 1
check "unformatted Scala staged in part: the index is untouched" "$(git show :Part.scala)" 'object   Part'
check "unformatted Scala staged in part: the working copy is untouched" "$(cat Part.scala)" "$(printf 'object   Part\n// not staged')"
reset

printf 'object   Path\n' >Kept.scala
commit Kept.scala
check "unformatted Scala, commit <path>: refused" "$rc" 1
check "unformatted Scala, commit <path>: the working copy is untouched" "$(cat Kept.scala)" 'object   Path'
reset

printf 'SYNTAX   x\n' >Kept.scala
git add Kept.scala
commit
check "Scala the formatter cannot read: refused" "$rc" 1
reset

printf 'object   Sp\n' >'Sp ace.scala'
git add 'Sp ace.scala'
commit
check "Scala with a space in its path: refused" "$rc" 1
check "Scala with a space in its path: the index is untouched" "$(git show ':Sp ace.scala')" 'object   Sp'
reset

printf 'object   Inner\n' >nested/Inner.scala
git add nested/Inner.scala
: >"$SBT_LOG"
commit
check "nested build: committed" "$rc" 0
check "nested build: formatted in the commit" "$(git show HEAD:nested/Inner.scala)" 'object Inner'
check "nested build: formatted by the nested build" "$(grep -c '/nested|.*scalafmtOnly' "$SBT_LOG")" 1
check "nested build: the root build formats nothing of it" "$(grep scalafmtOnly "$SBT_LOG" | grep -vc '/nested|')" 0
reset

echo "pre-commit: $pass passed, $fail failed"
[ "$fail" = 0 ]

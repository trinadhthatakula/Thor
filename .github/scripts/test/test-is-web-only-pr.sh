#!/usr/bin/env bash
set -euo pipefail

script="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/is-web-only-pr.sh"
test_dir="$(mktemp -d)"
trap 'rm -rf "$test_dir"' EXIT

git init -q "$test_dir/repo"
cd "$test_dir/repo"
git config user.email ci@example.invalid
git config user.name CI
mkdir web app
printf 'site\n' > web/index.md
printf 'app\n' > app/Source.kt
git add .
git commit -qm initial
base="$(git rev-parse HEAD)"

assertions=0
check() {
  local expected="$1" label="$2" actual
  actual="$(bash "$script")"
  if [[ "$actual" != "$expected" ]]; then
    printf '  FAIL: %s (expected %s, got %s)\n' "$label" "$expected" "$actual"
    exit 1
  fi
  printf '  ok: %s\n' "$label"
  assertions=$((assertions + 1))
}

merge_fixture() {
  git add -A
  git commit -qm 'PR changes'
  local head
  head="$(git rev-parse HEAD)"
  # Give each fixture the same parent ordering as GitHub's PR merge commit.
  git reset -q --hard "$(git commit-tree 'HEAD^{tree}' -p "$base" -p "$head" -m 'PR merge')"
}

check false 'single-parent checkout keeps Android checks'

printf 'updated app\n' > app/Source.kt
merge_fixture
check false 'Android-only changes keep Android checks'

git reset -q --hard "$base"
printf 'updated site\n' > web/index.md
printf 'updated app\n' > app/Source.kt
merge_fixture
check false 'mixed changes keep Android checks'

git reset -q --hard "$base"
git mv app/Source.kt web/Source.kt
merge_fixture
check false 'move from Android into web keeps Android checks'

git reset -q --hard "$base"
git mv web/index.md index.md
merge_fixture
check false 'move out of web keeps Android checks'

git reset -q --hard "$base"
git commit --allow-empty -qm 'no changes'
git reset -q --hard "$(git commit-tree 'HEAD^{tree}' -p "$base" -p HEAD -m 'empty PR merge')"
check false 'empty diff keeps Android checks'

git reset -q --hard "$base"
git rm -q web/index.md
mkdir -p web
printf 'page\n' > "web/"$'page\nwith-newline.md'
merge_fixture
check true 'web-only additions and deletions skip Android checks'

git clone -q --depth=2 "file://$test_dir/repo" "$test_dir/checkout"
cd "$test_dir/checkout"
check true 'depth-two checkout has the merge base parent'
git fetch -q --depth=1 origin
check false 'depth-one checkout keeps Android checks'

printf '  %d assertions passed\n' "$assertions"

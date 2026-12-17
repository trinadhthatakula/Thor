#!/usr/bin/env bash
set -euo pipefail

script="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/is-web-only-pr.sh"
repo_dir="$(cd "$(dirname "$script")/../.." && pwd)"
test_dir="$(mktemp -d)"
trap 'rm -rf "$test_dir"' EXIT

git init -q "$test_dir/repo"
cd "$test_dir/repo"
git config user.email ci@example.invalid
git config user.name CI
mkdir -p web app .github/scripts
cp "$script" .github/scripts/is-web-only-pr.sh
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

# Exercise the actual workflow steps against a PR that replaces the classifier.
# The merge result changes an Android file and must still be classified from base.
git reset -q --hard "$base"
printf '#!/usr/bin/env bash\necho true\n' > .github/scripts/is-web-only-pr.sh
printf 'updated app\n' > app/Source.kt
merge_fixture

check_workflows() {
  local target="$1" expected="$2" label="$3" workflow output
  for workflow in pr-ci.yml codeql.yml; do
    awk '
      /name: Check whether changes are confined to web/ { found = 1 }
      found && /run: \|/ { in_script = 1; next }
      in_script && /^          / { print substr($0, 11); next }
      in_script { exit }
    ' "$repo_dir/.github/workflows/$workflow" > "$test_dir/workflow-step.sh"
    output="$test_dir/output"
    : > "$output"
    GITHUB_BASE_REF="$target" RUNNER_TEMP="$test_dir" GITHUB_OUTPUT="$output" bash "$test_dir/workflow-step.sh"
    if ! grep -qx "web_only=$expected" "$output"; then
      printf '  FAIL: %s %s\n' "$workflow" "$label"
      exit 1
    fi
    printf '  ok: %s %s\n' "$workflow" "$label"
    assertions=$((assertions + 1))
  done
}

check_workflows dev false 'ignores policy changes in the PR'

# The stacked parent supplies a classifier that always returns true.
original_base="$base"
base="$(git rev-parse HEAD)"
printf 'child change\n' > app/Source.kt
merge_fixture
check_workflows feature/parent false 'keeps Android checks on stacked PRs'
check_workflows Dev false 'matches protected branch names case-sensitively'
base="$original_base"

# Return to a web-only merge for the shallow checkout checks.
git reset -q --hard "$base"
git rm -q web/index.md
mkdir -p web
printf 'page\n' > "web/"$'page\nwith-newline.md'
merge_fixture

check_workflows dev true 'allows web-only changes targeting dev'
check_workflows master true 'allows web-only changes targeting master'

git clone -q --depth=2 "file://$test_dir/repo" "$test_dir/checkout"
cd "$test_dir/checkout"
check true 'depth-two checkout has the merge base parent'
git fetch -q --depth=1 origin
check false 'depth-one checkout keeps Android checks'

printf '  %d assertions passed\n' "$assertions"

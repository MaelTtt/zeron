#!/usr/bin/env bash
# Merge an upstream release into the current branch.
#   scripts/fork/sync.sh            the latest stable release
#   scripts/fork/sync.sh v0.3.41    a given one
# Exits 2 with the conflicted files listed when it needs a person; fix them,
# then `git add` and `git commit`.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

upstream=https://github.com/zeronsh/zeron
tag="${1:-}"
if [ -z "$tag" ]; then
  location="$(curl -fsS -o /dev/null -w '%{redirect_url}' "$upstream/releases/latest")"
  tag="${location##*/}"
fi
[[ "$tag" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "not a stable release tag: '$tag'" >&2; exit 1; }
[ -z "$(git status --porcelain --untracked-files=no)" ] || { echo "commit your changes first" >&2; exit 1; }

git fetch --quiet --no-tags "$upstream" "refs/tags/$tag"
commit="$(git rev-parse 'FETCH_HEAD^{commit}')"
if git merge-base --is-ancestor "$commit" HEAD; then
  echo "already contains $tag"
  exit 0
fi

git merge --no-ff --no-commit "$commit" || true

# Upstream's workflows publish to Zeron's own infrastructure: none run here.
git ls-files .github/workflows | sed '/\/fork-/d' | sort -u | xargs -r git rm -rqf --

conflicts="$(git diff --name-only --diff-filter=U)"
others="$(grep -vE '(^|/)Cargo\.lock$' <<<"$conflicts" || true)"
if [ -n "$others" ]; then
  echo "merging $tag conflicts in:"
  sed 's/^/  /' <<<"$others"
  exit 2
fi
if [ -n "$conflicts" ]; then
  # Take upstream's locks and let cargo add only what the fork needs on top.
  for lock in $conflicts; do
    git checkout --quiet --theirs -- "$lock"
    (cd "$(dirname "$lock")" && cargo metadata --format-version 1 >/dev/null)
    git add -- "$lock"
  done
fi
git commit --quiet -m "Merge Zeron $tag"
echo "merged $tag"

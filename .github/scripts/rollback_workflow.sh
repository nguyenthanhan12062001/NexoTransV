#!/usr/bin/env bash
set -euo pipefail

# Independent workflow rollback script:
# Restores .github/ to a previous commit SHA or workflow-v* tag WITHOUT touching app source code,
# WITHOUT losing Git history, and WITHOUT modifying existing app release tags.

if [[ $# -lt 1 ]]; then
  echo "Usage: $0 <target-commit-or-workflow-tag> [--dry-run]" >&2
  exit 1
fi

TARGET_REF="$1"
DRY_RUN="${2:-}"

if ! git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  echo "ERROR: Must be run inside a Git repository." >&2
  exit 1
fi

if [[ -n "$(git status --porcelain -- .github)" ]]; then
  echo "ERROR: Uncommitted changes exist in .github/. Commit or stash them before rollback." >&2
  exit 1
fi

BEFORE_SHA="$(git rev-parse HEAD)"
RESOLVED_TARGET="$(git rev-parse --verify "${TARGET_REF}^{commit}")"

echo "Pre-rollback HEAD: $BEFORE_SHA"
echo "Target workflow ref ($TARGET_REF) resolved to commit: $RESOLVED_TARGET"

echo "Files affected in .github/:"
git diff --stat "$BEFORE_SHA" "$RESOLVED_TARGET" -- .github/

if [[ "$DRY_RUN" == "--dry-run" ]]; then
  echo "[DRY RUN] No changes applied."
  exit 0
fi

git checkout "$RESOLVED_TARGET" -- .github/

if python3 .github/scripts/validate_workflows.py --strict-pinning; then
  echo "Restored .github/ passed workflow validation."
else
  echo "ERROR: Restored .github/ failed validation. Aborting rollback commit." >&2
  git checkout "$BEFORE_SHA" -- .github/
  exit 1
fi

git add .github/
if git diff --cached --quiet; then
  echo "No workflow differences between HEAD and $TARGET_REF."
  exit 0
fi

git commit -m "chore(ci): rollback workflows to ${TARGET_REF} (${RESOLVED_TARGET:0:8})"
AFTER_SHA="$(git rev-parse HEAD)"

echo "Workflow rollback complete."
echo "Before commit: $BEFORE_SHA"
echo "After commit:  $AFTER_SHA"
echo "App source code and app release tags were NOT modified."

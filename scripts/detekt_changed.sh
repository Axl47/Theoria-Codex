#!/usr/bin/env bash
# Usage: scripts/detekt_changed.sh [base-ref]   (default base: origin/main)
#
# Early warning for a pre-push hook: runs Detekt without type resolution on the production Kotlin
# files changed since the merge base with base-ref, committed or not, using the repo's Detekt config.
# Prints only findings and a one-line summary; exits non-zero on findings.
# The type-resolved Detekt in scripts/check.sh stays the authority.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
source scripts/detekt_cli.sh

base="$(git merge-base "${1:-origin/main}" HEAD)"

# Changed or untracked Kotlin files that still exist, limited to the sources check.sh's Detekt analyses.
files=()
while IFS= read -r file; do
  [[ -f "$file" ]] && detekt_production_source "$file" || continue
  files+=("$PWD/$file")
done < <({ git diff --name-only "$base" -- '*.kt'; git ls-files --others --exclude-standard -- '*.kt'; } | sort -u)

(( ${#files[@]} > 0 )) || exit 0
detekt_light 'changed files' "${files[@]}"

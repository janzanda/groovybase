#!/usr/bin/env bash
# Fails when a test of the last build was skipped, or when there is no test report at all.
#
# Tests that need Docker are skipped where Docker is not available. Where the build is expected to
# run all of them, a skipped test must not pass unnoticed.
#
# usage: require-no-skipped-tests.sh [<directory of the build>]     (default: the current directory)
set -euo pipefail

root="${1:-.}"
reports=$(find "$root" -path '*/target/surefire-reports/TEST-*.xml' -type f | sort)
if [ -z "$reports" ]; then
    echo "No test reports under $root: run the build first" >&2
    exit 1
fi

skipped=0
while IFS= read -r report; do
    count=$(grep -c '<skipped' "$report" || true)
    if [ "$count" -gt 0 ]; then
        echo "skipped: $count in $(basename "$report" .xml | sed 's/^TEST-//')" >&2
        skipped=$((skipped + count))
    fi
done <<< "$reports"

total=$(echo "$reports" | wc -l | tr -d ' ')
if [ "$skipped" -gt 0 ]; then
    echo "$skipped test(s) were skipped; all of them are expected to run here" >&2
    exit 1
fi
echo "No test was skipped ($total test classes)"

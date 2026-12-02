#!/usr/bin/env bash
# Checks that this branch, the 3.x line, has a counterpart of every commit of the 4.x line.
#
# usage: check-ports.sh [<ref of the 4.x line> [<ref of the 3.x line>]]     (default: origin/main HEAD)
#
# A commit of the 4.x line counts as ported when a commit of this branch names it in its message the
# way "git cherry-pick -x" does:
#
#     (cherry picked from commit <full sha>)
#
# A commit this line has no use for is listed in .github/not-ported.txt of the 3.x line, with the
# reason. Only the commits made after the two lines parted are looked at.
set -euo pipefail

upstream="${1:-origin/main}"
here="${2:-HEAD}"
cd "$(dirname "$0")/../.."

base=$(git merge-base "$upstream" "$here")
ported=$(git log --format=%B "$base..$here" \
    | sed -n 's/^(cherry picked from commit \([0-9a-f]\{40\}\))$/\1/p')
listed=$(git show "$here:.github/not-ported.txt" 2>/dev/null | sed 's/#.*//' | awk 'NF { print $1 }')

missing=0
total=0
for sha in $(git rev-list --reverse --no-merges "$base..$upstream"); do
    total=$((total + 1))
    if grep -qx "$sha" <<< "$ported" || grep -qx "$sha" <<< "$listed"; then
        continue
    fi
    echo "not in the 3.x line: $(git log -1 --format='%H %s' "$sha")" >&2
    missing=$((missing + 1))
done

if [ "$missing" -gt 0 ]; then
    echo "$missing of $total commit(s) of $upstream have no counterpart in $here." >&2
    echo "Port them with 'git cherry-pick -x <sha>', or list them in .github/not-ported.txt." >&2
    exit 1
fi
echo "Every one of the $total commit(s) of $upstream since $(git rev-parse --short "$base") is in $here or listed as not needed"

#!/usr/bin/env sh
set -eu

if [ "$#" -ne 2 ]; then
    printf 'Usage: %s VERSION VERSION_CODE\n' "$0" >&2
    exit 2
fi

version=$1
version_code=$2
project_dir=$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)
properties="$project_dir/gradle.properties"

branch=$(git -C "$project_dir" symbolic-ref --quiet --short HEAD || true)
if [ "$branch" != develop ]; then
    printf 'Start the next version on develop, not %s.\n' "${branch:-detached HEAD}" >&2
    exit 1
fi

python3 "$project_dir/scripts/verify-version.py" --check-next "$version" "$version_code"

temporary=$(mktemp "$properties.XXXXXX")
trap 'rm -f "$temporary"' EXIT HUP INT TERM
awk -v version="$version" -v code="$version_code" '
    /^[[:space:]]*magicDeskVersionName[[:space:]]*=/ {
        print "magicDeskVersionName=" version
        next
    }
    /^[[:space:]]*magicDeskVersionCode[[:space:]]*=/ {
        print "magicDeskVersionCode=" code
        next
    }
    { print }
' "$properties" > "$temporary"
mv "$temporary" "$properties"
trap - EXIT HUP INT TERM

notes="$project_dir/docs/releases/$version.md"
if [ ! -e "$notes" ]; then
    mkdir -p "$(dirname "$notes")"
    printf '# MagicDesk %s\n' "$version" > "$notes"
fi

printf 'Started MagicDesk %s development cycle (versionCode %s).\n' \
    "$version" "$version_code"

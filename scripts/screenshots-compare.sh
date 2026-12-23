#!/usr/bin/env bash
# Diagnostics next to `:showcase:gallery:verifyScreenshots`, which is byte-exact and authoritative only on
# the machine that recorded the baselines (docs/gates.md).
#
#   scripts/screenshots-compare.sh render [--keep] <base-rev> <head-rev>
#       Renders both revisions on this machine, each from a `git archive` copy with its committed
#       baselines deleted, and compares the PNGs byte for byte. The working tree is not touched.
#       Two full builds and renders. --keep leaves the copies on disk and prints where.
#   scripts/screenshots-compare.sh tolerant <expected-dir> <actual-dir>
#       Contrast-tolerant comparison of two PNG trees (scripts/screenshots_tolerant_diff.py). Of a
#       repository checkout only the snapshots/ directories are read. Reference only.
#       Needs Python with Pillow and NumPy; PYTHON selects the interpreter (default python3).
#
#   STAPEL_GATE_HEAP   Gradle heap of a render (default 6g)
#
# Exit: 0 no difference, 1 differences, 2 bad arguments or a render that failed.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"

usage() { sed -n '2,/^set -euo/p' "$0" | sed -e '$d' -e 's/^# \{0,1\}//'; }
die() { echo "screenshots-compare: $*" >&2; exit 2; }

tolerant() {
    [ $# -eq 2 ] || die "tolerant needs <expected-dir> <actual-dir> (--help)"
    [ -d "$1" ] || die "not a directory: $1"
    [ -d "$2" ] || die "not a directory: $2"
    local only=""
    if [ -f "$1/settings.gradle.kts" ] || [ -f "$2/settings.gradle.kts" ]; then only="--snapshots-only"; fi
    exec "${PYTHON:-python3}" "$ROOT/scripts/screenshots_tolerant_diff.py" $only "$1" "$2"
}

snapshot_list() { # tree
    (cd "$1" && find . -name build -prune -o -path '*/snapshots/*.png' -print | LC_ALL=C sort)
}

render_side() { # name commit
    local dir="$WORK/$1"
    mkdir "$dir"
    git -C "$ROOT" archive "$2" | tar -x -C "$dir"
    find "$dir" -path '*/snapshots/*.png' -delete
    echo "screenshots-compare: rendering $1 ($2), log $WORK/$1.log"
    if ! (cd "$dir" && ./gradlew --no-daemon \
        "-Dorg.gradle.jvmargs=-Xmx${STAPEL_GATE_HEAP:-6g} -XX:+UseParallelGC -Dfile.encoding=UTF-8" \
        :showcase:gallery:recordScreenshots) >"$WORK/$1.log" 2>&1; then
        KEEP=1
        tail -n 40 "$WORK/$1.log" >&2
        die "the render of $1 failed"
    fi
}

render() {
    KEEP=0
    if [ "${1:-}" = "--keep" ]; then KEEP=1; shift; fi
    [ $# -eq 2 ] || die "render needs <base-rev> <head-rev> (--help)"
    local base head
    base="$(git -C "$ROOT" rev-parse --verify --quiet "$1^{commit}")" || die "not a revision: $1"
    head="$(git -C "$ROOT" rev-parse --verify --quiet "$2^{commit}")" || die "not a revision: $2"
    [ "$(uname -s)" = "Darwin" ] || die "screenshots render on macOS only"
    # shellcheck source=scripts/env.sh
    . "$ROOT/scripts/env.sh"

    WORK="$(mktemp -d "${TMPDIR:-/tmp}/screenshots-compare.XXXXXX")"
    trap 'if [ "$KEEP" -eq 1 ]; then echo "screenshots-compare: renders kept in $WORK"; else rm -rf "$WORK"; fi' EXIT
    render_side base "$base"
    render_side head "$head"

    snapshot_list "$WORK/base" >"$WORK/base.list"
    snapshot_list "$WORK/head" >"$WORK/head.list"
    [ -s "$WORK/base.list" ] && [ -s "$WORK/head.list" ] || die "a render wrote no snapshots"

    local unchanged=0 changed=0 added=0 removed=0 file
    while IFS= read -r file; do
        if cmp -s "$WORK/base/$file" "$WORK/head/$file"; then
            unchanged=$((unchanged + 1))
        else
            changed=$((changed + 1))
            echo "CHANGED ${file#./}"
        fi
    done < <(LC_ALL=C comm -12 "$WORK/base.list" "$WORK/head.list")
    while IFS= read -r file; do
        added=$((added + 1))
        echo "ADDED ${file#./}"
    done < <(LC_ALL=C comm -13 "$WORK/base.list" "$WORK/head.list")
    while IFS= read -r file; do
        removed=$((removed + 1))
        echo "REMOVED ${file#./}"
    done < <(LC_ALL=C comm -23 "$WORK/base.list" "$WORK/head.list")

    echo "unchanged=$unchanged changed=$changed added=$added removed=$removed"
    [ $((changed + added + removed)) -eq 0 ]
}

case "${1:-}" in
    render) shift; render "$@" ;;
    tolerant) shift; tolerant "$@" ;;
    -h|--help) usage ;;
    *) usage >&2; exit 2 ;;
esac

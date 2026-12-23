#!/usr/bin/env bash
# Whether a pushed range needs the Apple-target gate, and whether its tip proves the gate passed. One rule,
# called by .githooks/pre-push and by the `apple-gate` job of .github/workflows/ci.yml.
#
#   scripts/apple-proof.sh relevant <path>       exit 0 when a change to <path> needs the gate
#   scripts/apple-proof.sh first <base> <tip>    print the first such path of the range, nothing when none
#   scripts/apple-proof.sh proof <tip>           exit 0 when <tip> carries the proof for its own tree
#   scripts/apple-proof.sh check <base> <tip>    exit 1, saying why, when the range needs a proof and lacks it
#
# The proof is one line in a commit message, printed by `scripts/ios-gate.sh --trailer` from a receipt:
#
#   Apple-Gate: <tree hash> pass skipped=<n>
#
# It counts when <tree hash> is the tree of <tip> and the line is in the message of <tip> or of one of its
# parents (a merge commit made on GitHub has the tree of a branch head that contains the base). A line for any
# other tree proves nothing. It is the committer's statement, not a signature.
set -euo pipefail

# Every path needs the gate except the ones listed: documentation and change notes, repository tooling other
# than the gate itself, JVM-only, Android-only and wasmJs-only source sets and ABI dumps, and the web tooling.
relevant() {
    case "$1" in
        scripts/ios-gate.sh) return 0 ;;
        *.md|docs/*|.changes/*|LICENSE|.editorconfig|.gitignore) return 1 ;;
        .github/*|.githooks/*|scripts/*) return 1 ;;
        */src/jvm*/*|*/src/android*/*|*/src/wasmJs*/*) return 1 ;;
        */api/jvm/*|*/api/android/*) return 1 ;;
        samples/shop-mobile/androidApp/*|samples/shop-mobile/desktopApp/*|samples/shop-mobile/webApp/*) return 1 ;;
        templates/web-app/*|showcase/web/*|tools/web/*|kotlin-js-store/*|*/kotlin-js-store/*) return 1 ;;
        gradle/karma.config.d/*|gradle/wasm-opt-out.properties|gradle/wasm-ready.txt) return 1 ;;
        *) return 0 ;;
    esac
}

# A base that is empty, all zeros or not in this clone leaves the range unreadable: the gate is needed.
first_relevant() { # base tip
    local base="$1" tip="$2" changed path
    case "$base" in *[!0]*) ;; *) base="" ;; esac
    if [ -z "$base" ] || ! git cat-file -e "$base^{commit}" 2>/dev/null; then
        echo "(the pushed range cannot be read)"
        return 0
    fi
    changed="$(git -c core.quotePath=false diff --name-only --no-renames "$base" "$tip")"
    while IFS= read -r path; do
        if [ -n "$path" ] && relevant "$path"; then
            echo "$path"
            return 0
        fi
    done <<<"$changed"
}

proof() { # tip
    local tree commit message
    tree="$(git rev-parse "$1^{tree}")"
    for commit in $(git rev-list --parents -n 1 "$1"); do
        message="$(git log -1 --format=%B "$commit" | tr -d '\r')"
        if grep -qE "^Apple-Gate: $tree pass skipped=[0-9]+\$" <<<"$message"; then
            grep -E "^Apple-Gate: $tree " <<<"$message" | head -n 1
            return 0
        fi
    done
    return 1
}

check() { # base tip
    local path found tree
    path="$(first_relevant "$1" "$2")"
    if [ -z "$path" ]; then
        echo "apple-gate: no Apple-relevant path in the pushed range."
        return 0
    fi
    if found="$(proof "$2")"; then
        echo "apple-gate: $found"
        return 0
    fi
    tree="$(git rev-parse "$2^{tree}")"
    echo "apple-gate: FAILED. The range changes Apple-relevant paths (for example $path) and neither"
    echo "$2 nor a parent of it carries 'Apple-Gate: $tree pass skipped=<n>'."
    echo "On a Mac, with that tree checked out and clean:"
    echo "  scripts/ios-gate.sh"
    echo "  git commit --allow-empty -m 'chore: Apple-target gate passed' --trailer \"\$(scripts/ios-gate.sh --trailer)\""
    echo "  git push"
    return 1
}

case "${1:-}" in
    relevant) relevant "$2" ;;
    first) first_relevant "$2" "$3" ;;
    proof) proof "$2" ;;
    check) check "$2" "$3" ;;
    *) echo "usage: $0 relevant <path> | first <base> <tip> | proof <tip> | check <base> <tip>" >&2; exit 2 ;;
esac

#!/usr/bin/env bash
# Whether a push to main may go on after the last completed `ci` run on main. Called by .githooks/pre-push.
#
#   scripts/ci-main.sh check <remote url> <base> <tip>    exit 1, saying why, when that run is red and the
#                                                         pushed range is not its repair; exit 0 otherwise
#
# A push that repairs the run says so with a line in the message of one of its commits, naming that run:
#
#   Ci-Repair: <run id>
#
# The line answers for one run only: when a later run is red too, the next push names the later one.
# "Not known" never stops a push: no `gh`, no network, no permission, no run, a run that was cancelled, an
# answer later than 5 seconds, a remote that is not on GitHub. Rules tested by build-logic CiMainScriptTest.
set -uo pipefail

LIMIT_SECONDS=5

unknown() {
    echo "ci on main: not known ($1); the push goes on."
    exit 0
}

# The last completed run as "<id> <conclusion> <head sha> <url>". Killed at the limit: neither macOS nor Git for
# Windows has timeout(1). The answer goes through a file, so nothing left behind can hold this script's output.
last_run() { # owner/name
    local out pid watchdog status
    out="$(mktemp 2>/dev/null)" || return 1
    (
        GH_PROMPT_DISABLED=1 exec gh run list --repo "$1" --workflow ci.yml --branch main --event push \
            --status completed --limit 1 --json databaseId,conclusion,headSha,url \
            --jq '.[] | "\(.databaseId) \(.conclusion) \(.headSha) \(.url)"'
    ) </dev/null >"$out" 2>/dev/null &
    pid=$!
    ( sleep "$LIMIT_SECONDS"; kill -9 "$pid" ) </dev/null >/dev/null 2>&1 &
    watchdog=$!
    wait "$pid" 2>/dev/null
    status=$?
    kill "$watchdog" 2>/dev/null
    wait "$watchdog" 2>/dev/null
    head -n 1 "$out"
    rm -f "$out"
    [ "$status" -ne 137 ] || return 2
    [ "$status" -eq 0 ] || return 1
}

# Whether a commit of base..tip names the run. A base that is all zeros or not in this clone leaves the tip alone.
repairs() { # run base tip
    local range="$2..$3"
    git cat-file -e "$2^{commit}" 2>/dev/null || range="$3^!"
    git log --format=%B "$range" -- 2>/dev/null | tr -d '\r' | grep -cx "Ci-Repair: $1" >/dev/null
}

check() { # remote-url base tip
    local repo answer status run conclusion sha url
    repo="$(sed -nE 's#^.*github\.com[:/]+([^/]+/[^/]+)$#\1#p' <<<"${1%/}")"
    repo="${repo%.git}"
    [ -n "$repo" ] || unknown "the remote is not on GitHub"
    command -v gh >/dev/null 2>&1 || unknown "no gh on PATH"
    answer="$(last_run "$repo" 2>/dev/null)"
    status=$?
    [ "$status" -ne 2 ] || unknown "no answer within $LIMIT_SECONDS s"
    [ "$status" -eq 0 ] || unknown "gh failed: no network, no sign-in or no permission"
    [ -n "$answer" ] || unknown "no completed run"
    read -r run conclusion sha url <<<"$answer"
    case "$run" in ''|*[!0-9]*) unknown "gh's answer cannot be read" ;; esac
    case "$conclusion" in
        success)
            echo "ci on main: green (run $run, ${sha:0:12})."
            return 0 ;;
        failure|timed_out|startup_failure) ;;
        *) unknown "the last completed run, $run, ended as '$conclusion'" ;;
    esac
    if repairs "$run" "$2" "$3"; then
        echo "ci on main: RED (run $run, ${sha:0:12}, $conclusion); this push is its repair."
        return 0
    fi
    echo ""
    echo "REFUSING to push to main: its last completed ci run is RED ($conclusion)."
    echo "  run $run on ${sha:0:12}: $url"
    echo "What is pushed on top of a red main cannot be told from what broke it. See why, then repair it:"
    echo "  gh run view $run --log-failed"
    echo "The push that repairs it says so in the message of one of its commits:"
    echo "  git commit ... --trailer 'Ci-Repair: $run'"
    return 1
}

case "${1:-}" in
    check) [ $# -eq 4 ] || { echo "usage: $0 check <remote url> <base> <tip>" >&2; exit 2; }; check "$2" "$3" "$4" ;;
    *) echo "usage: $0 check <remote url> <base> <tip>" >&2; exit 2 ;;
esac

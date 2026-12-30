#!/usr/bin/env bash
# The Dokka gate of CI's `docs` job, for the modules changed against origin/main: the same task, failing on the
# same warnings.
#
#   scripts/docs-changed.sh [--base <rev>] [gradle arguments]   run it (default base: origin/main)
#   scripts/docs-changed.sh --list [--base <rev>]               print the Gradle tasks, run nothing
#
# Changed = the commits since the merge base with <rev>, the working tree and untracked files. A change to
# build-logic, the version catalog or a root build file runs every module. After the push origin/main holds the
# change: name the base, for example the last release's tag. Not seen here, only by CI: a module that did not
# change and whose KDoc links to a declaration a changed module renamed or removed.
# Exit: Gradle's status, 0 when no module with documentation changed, 2 when the base cannot be read.
# Rules tested by build-logic DocsChangedScriptTest.
set -euo pipefail

cd "$(dirname "$0")/.."
TASK=dokkaGeneratePublicationHtml
base=origin/main
list=0
args=()
while [ $# -gt 0 ]; do
    case "$1" in
        --list) list=1; shift ;;
        --base) [ $# -ge 2 ] || { echo "docs-changed: --base needs a revision" >&2; exit 2; }; base="$2"; shift 2 ;;
        *) args+=("$1"); shift ;;
    esac
done

# The Gradle task a changed path asks for; nothing when it has no part in a published module's documentation.
# Directory -> module name as in settings.gradle.kts; demo, e2e, showcase and tools (but the lint rules) have no Dokka.
task_of() { # path
    local a b c d e rest dir name
    case "$1" in
        build-logic/*/src/test/*|build-logic/*/src/functionalTest/*) return 0 ;;
        build-logic/*|gradle/libs.versions.toml|build.gradle.kts|settings.gradle.kts) echo "$TASK"; return 0 ;;
    esac
    IFS=/ read -r a b c d e rest <<<"$1"
    case "$a/$c" in
        substrate/*|capabilities/*) dir="$a/$b"; name="$b" ;;
        tools/rules) [ "$b" = lint ] || return 0; dir="$a/$b/$c"; name="tools:lint:rules" ;;
        bricks/domain) dir="$a/$b/$c"; name="stapel-$b" ;;
        bricks/ui|bricks/testing) dir="$a/$b/$c"; name="stapel-$b-$c" ;;
        bricks/adapters) dir="$a/$b/$c/$d"; name="stapel-$b-$d" ;;
        bricks/parts)
            dir="$a/$b/$c/$d/$e"
            case "$e" in
                domain) name="stapel-$b-$d" ;;
                ui) name="stapel-$b-$d-ui" ;;
                *) return 0 ;;
            esac ;;
        *) return 0 ;;
    esac
    case "${1#"$dir"/}" in
        src/*Test/*) return 0 ;;
        src/*|build.gradle.kts) ;;
        *) return 0 ;;
    esac
    # A module that was removed has nothing to check.
    [ ! -f "$dir/build.gradle.kts" ] || echo ":$name:$TASK"
}

fork="$(git merge-base "$base" HEAD 2>/dev/null)" || {
    echo "docs-changed: no common commit with '$base' (git fetch origin, or --base <rev>)" >&2
    exit 2
}
changed="$(git -c core.quotePath=false diff --name-only --no-renames "$fork"; git -c core.quotePath=false ls-files --others --exclude-standard)"
tasks="$(while IFS= read -r path; do task_of "$path"; done <<<"$changed" | sort -u)"
if grep -qx "$TASK" <<<"$tasks"; then tasks="$TASK"; fi

if [ "$list" -eq 1 ]; then
    [ -z "$tasks" ] || echo "$tasks"
    exit 0
fi
if [ -z "$tasks" ]; then
    echo "docs-changed: no module with documentation changed against $base (${fork:0:12})."
    exit 0
fi
echo "docs-changed: against $base (${fork:0:12}):"
echo "$tasks" | sed 's/^/  /'
# shellcheck disable=SC2086 # one task per word
exec ./gradlew $tasks --continue ${args[@]+"${args[@]}"}

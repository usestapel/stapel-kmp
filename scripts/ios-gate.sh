#!/usr/bin/env bash
# The Apple-target gate, run on a developer's Mac: what CI does not run automatically because it needs
# Xcode (.github/workflows/ios.yml holds the same commands for a manual run).
#
#   scripts/ios-gate.sh                    every step, stop at the first failure, write a receipt on success
#   scripts/ios-gate.sh --keep-going       every step, run past failures and report all of them
#   scripts/ios-gate.sh --only <step>      one step (repeatable); never writes a receipt
#   scripts/ios-gate.sh --list             the steps
#   scripts/ios-gate.sh --trailer          the Apple-Gate commit-message line, from the receipt of HEAD's tree
#
# A receipt, .gates/ios/<tree hash>.txt, is written only when every step ran on a clean working tree that
# did not move during the run. A push to main needs it and the line --trailer prints in the pushed commit
# (scripts/apple-proof.sh, docs/gates.md). A skipped step is named in the receipt and counted in that line.
#
# Steps run one after another with one Gradle invocation at a time; the gate does not start while another
# Gradle client runs. Toolchain: scripts/env.sh. Xcode is DEVELOPER_DIR, else /Applications/Xcode.app;
# `xcode-select` is not consulted. Environment:
#   STAPEL_GATE_HEAP             Gradle heap of the repository build (default 6g)
#   K7_PYTHON, K15_PYTHON        Python 3.12 for the two backend stands (default python3.12)
# Exit: 0 passed, 1 a step failed or the tree changed, 2 the gate did not start.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SAMPLE="$ROOT/samples/shop-mobile"
STEPS="publish-staging ios-tests ios-floor consumer-ios ios-bridges sample-ios sample-oldest-ios screenshots"
SKIPPED=3
STAND_URL="http://127.0.0.1:18731/"
PROFILES_STAND_URL="http://127.0.0.1:18761/"

describe() {
    case "$1" in
        publish-staging) echo "publish every module to an empty build/staging-repo" ;;
        ios-tests) echo "iosSimulatorArm64Test of every module" ;;
        ios-floor) echo "checkIosBinaries over the staging klibs and test executables" ;;
        consumer-ios) echo "consumer-smoke's iOS tests, by coordinates from the staging repo" ;;
        ios-bridges) echo "the Swift bridges compiled against the pinned vendor packages" ;;
        sample-ios) echo "shop-mobile: iOS tests with stand walks, app, XCUITest, push walk, iOS floor" ;;
        sample-oldest-ios) echo "shop-mobile on the oldest installed iOS runtime, 17.x or older (skipped without one)" ;;
        screenshots) echo "screenshot baselines, pixel for pixel" ;;
    esac
}

usage() { sed -n '2,/^set -euo/p' "$0" | sed -e '$d' -e 's/^# \{0,1\}//'; }

only=""
keep_going=0
while [ $# -gt 0 ]; do
    case "$1" in
        --list)
            for s in $STEPS; do printf '%-18s %s\n' "$s" "$(describe "$s")"; done
            exit 0 ;;
        --trailer)
            tree="$(git -C "$ROOT" rev-parse 'HEAD^{tree}')"
            skipped="$(sed -n 's/^skipped: \([0-9][0-9]*\)$/\1/p' "$ROOT/.gates/ios/$tree.txt" 2>/dev/null || true)"
            [ -n "$skipped" ] || { echo "ios-gate: no receipt for HEAD's tree $tree; run scripts/ios-gate.sh" >&2; exit 1; }
            echo "Apple-Gate: $tree pass skipped=$skipped"
            exit 0 ;;
        --only)
            [ $# -ge 2 ] || { echo "ios-gate: --only needs a step (--list)" >&2; exit 2; }
            case " $STEPS " in
                *" $2 "*) only="$only $2" ;;
                *) echo "ios-gate: unknown step '$2' (--list)" >&2; exit 2 ;;
            esac
            shift 2 ;;
        --keep-going) keep_going=1; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "ios-gate: unknown argument '$1' (--help)" >&2; exit 2 ;;
    esac
done

cd "$ROOT"

others="$(pgrep -f 'gradlew|GradleWrapperMain|gradle-wrapper\.jar' || true)"
if [ -n "$others" ]; then
    echo "ios-gate: another Gradle client is running; wait for it to finish. Processes:" >&2
    for pid in $others; do ps -o pid=,command= -p "$pid" >&2 || true; done
    exit 2
fi

[ "$(uname -s)" = "Darwin" ] || { echo "ios-gate: the Apple-target gate needs macOS with Xcode" >&2; exit 2; }
if [ -z "${DEVELOPER_DIR:-}" ]; then
    DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer
    [ -d "$DEVELOPER_DIR" ] || { echo "ios-gate: no Xcode at $DEVELOPER_DIR; export DEVELOPER_DIR=<Xcode.app>/Contents/Developer" >&2; exit 2; }
fi
export DEVELOPER_DIR
# shellcheck source=scripts/env.sh
. "$ROOT/scripts/env.sh"
xcode_version="$(xcodebuild -version 2>/dev/null | tr '\n' ' ' || true)"
[ -n "$xcode_version" ] || { echo "ios-gate: xcodebuild does not run with DEVELOPER_DIR=${DEVELOPER_DIR:-unset} (scripts/doctor.sh)" >&2; exit 2; }
jdk_version="$("${JAVA_HOME:-/nonexistent}/bin/java" -version 2>&1 | head -n 1 || true)"
case "$jdk_version" in
    *'"21'*) ;;
    *) echo "ios-gate: JDK 21 not found (scripts/doctor.sh)" >&2; exit 2 ;;
esac

runtimes="$(xcrun simctl list runtimes 2>/dev/null | sed -n 's/^\(iOS [0-9.]*\) .*/\1/p' | tr '\n' ';' || true)"

head_sha="$(git rev-parse HEAD)"
tree_sha="$(git rev-parse 'HEAD^{tree}')"
receipt="$ROOT/.gates/ios/$tree_sha.txt"
if [ -z "$only" ]; then
    if [ -n "$(git status --porcelain)" ]; then
        echo "ios-gate: the working tree is not clean, so no receipt could be written:" >&2
        git status --porcelain >&2
        echo "Commit first, or run single steps with --only." >&2
        exit 2
    fi
    # A new full run replaces the verdict on this tree.
    rm -f "$receipt"
fi

# No daemon stays behind a step. The retry properties are undocumented Gradle internals and may have no effect;
# nothing may rely on them.
export GRADLE_OPTS="${GRADLE_OPTS:-} -Dorg.gradle.daemon=false -Dorg.gradle.internal.network.retry.max.attempts=7 -Dorg.gradle.internal.network.retry.initial.backOff=2000"
HEAP="-Dorg.gradle.jvmargs=-Xmx${STAPEL_GATE_HEAP:-6g} -XX:+UseParallelGC -Dfile.encoding=UTF-8"

root_gradle() { ./gradlew "$HEAP" "$@"; }

# What a step adds to its line in the summary and the receipt (steps run in subshells, hence a file).
NOTE="$(mktemp)"
trap 'rm -f "$NOTE"' EXIT
note() { echo "$*" >"$NOTE"; }
note_simulator() { note "simulator $(cat "$SAMPLE/build/ios-smoke/runtime.txt" 2>/dev/null || echo unknown)"; }

need_staging() {
    [ -d "$ROOT/build/staging-repo" ] || { echo "ios-gate: no build/staging-repo; run the publish-staging step first" >&2; return 1; }
}

# Starts a backend stand and records it for stands_down, unless it was already running.
stand_up() { # script
    if "$1" status | grep -q 'running pid'; then
        "$1" up
    else
        STARTED_STANDS="$STARTED_STANDS $1"
        "$1" up
    fi
}

stands_down() {
    local stand
    for stand in $STARTED_STANDS; do "$stand" down || true; done
}

step_publish_staging() {
    rm -rf "$ROOT/build/staging-repo"
    root_gradle publishAllPublicationsToStagingRepository
}

step_ios_tests() { root_gradle iosSimulatorArm64Test --continue; }

step_ios_floor() {
    need_staging
    root_gradle checkIosBinaries
}

step_consumer_ios() {
    need_staging
    root_gradle -p consumer-smoke iosSimulatorArm64Test
}

step_ios_bridges() {
    need_staging
    root_gradle -p ios-bridges/check :shared:assembleSharedReleaseXCFramework
    cd "$ROOT/ios-bridges"
    xcodebuild -scheme StapelBridges -destination 'generic/platform=iOS Simulator' -derivedDataPath build/derived build
}

sample_train_matches() {
    local train sample
    train="$(sed -n 's/^VERSION_NAME=//p' "$ROOT/gradle.properties")"
    sample="$(sed -n 's/^stapel.version=//p' "$SAMPLE/gradle.properties")"
    [ "$train" = "$sample" ] || { echo "samples/shop-mobile stapel.version=$sample, train $train" >&2; return 1; }
}

step_sample_ios() {
    need_staging
    sample_train_matches
    export K7_PYTHON="${K7_PYTHON:-python3.12}" K15_PYTHON="${K15_PYTHON:-python3.12}"
    STARTED_STANDS=""
    trap stands_down EXIT
    stand_up "$ROOT/bricks/auth/e2e/stand/stand.sh"
    stand_up "$ROOT/bricks/profiles/e2e/stand/stand.sh"
    cd "$SAMPLE"
    ./gradlew :shared:iosSimulatorArm64Test :shared:linkDebugFrameworkIosSimulatorArm64 \
        "-Pstapel.walk.baseUrl=$STAND_URL" "-Pstapel.walk.profilesBaseUrl=$PROFILES_STAND_URL"
    SHOP_STAND_URL="$STAND_URL" scripts/ios-smoke.sh --uitest
    SHOP_STAND_URL="$STAND_URL" scripts/ios-smoke.sh --push
    note_simulator
    cd "$ROOT"
    root_gradle checkIosBinaries \
        -Pstapel.ios.binaries=samples/shop-mobile/shared/build/xcode-frameworks,samples/shop-mobile/build/ios-smoke/derived/Build/Products/Debug-iphonesimulator/ShopMobile.app
}

# The UDID of an iPhone on the oldest installed iOS runtime when that runtime is 17.x or older, or nothing.
# iOS 17 is the oldest simulator Xcode 27 runs: the floor that can be executed (docs/gates.md).
oldest_iphone() {
    xcrun simctl list devices available -j | python3 -c '
import json,re,sys
d=json.load(sys.stdin)["devices"]
ver=lambda rt: [int(x) for x in re.findall(r"\d+", rt.rsplit("iOS", 1)[-1])]
for rt in sorted((r for r in d if ".iOS-" in r), key=ver):
    if ver(rt)[0] > 17: break
    for x in d[rt]:
        if x["name"].startswith("iPhone"): print(x["udid"]); sys.exit()'
}

step_sample_oldest_ios() {
    local udid
    udid="$(oldest_iphone)"
    if [ -z "$udid" ]; then
        note "install the iOS 17 runtime"
        echo "ios-gate: no iPhone simulator on iOS 17 or older. Install the iOS 17 runtime:"
        echo "  DEVELOPER_DIR=$DEVELOPER_DIR xcodebuild -downloadPlatform iOS -buildVersion 17.5 -architectureVariant universal"
        echo "If it is installed already, create an iPhone simulator on it (Xcode > Window > Devices and Simulators)."
        return "$SKIPPED"
    fi
    need_staging
    sample_train_matches
    export K7_PYTHON="${K7_PYTHON:-python3.12}"
    STARTED_STANDS=""
    trap stands_down EXIT
    stand_up "$ROOT/bricks/auth/e2e/stand/stand.sh"
    cd "$SAMPLE"
    ./gradlew :shared:iosSimulatorArm64Test "-Pstapel.walk.baseUrl=$STAND_URL" "-Pstapel.ios.simulator=$udid"
    SHOP_STAND_URL="$STAND_URL" scripts/ios-smoke.sh --uitest "$udid"
    note_simulator
}

step_screenshots() { root_gradle :showcase:gallery:verifyScreenshots; }

results=""
failed=0
skipped=0
for step in $STEPS; do
    if [ -n "$only" ]; then
        case " $only " in *" $step "*) ;; *) continue ;; esac
    fi
    if [ "$failed" -ne 0 ] && [ "$keep_going" -eq 0 ]; then
        results="$results  $step: NOT-RUN
"
        continue
    fi
    printf '\n=== ios-gate: %s: %s ===\n' "$step" "$(describe "$step")"
    # A subshell outside any condition keeps errexit on inside the step.
    : >"$NOTE"
    set +e
    ( set -e; "step_$(echo "$step" | tr - _)" )
    status=$?
    set -e
    case "$status" in
        0) verdict=PASS ;;
        "$SKIPPED") verdict=SKIP; skipped=$((skipped + 1)) ;;
        *) verdict=FAIL; failed=1 ;;
    esac
    detail="$(cat "$NOTE")"
    results="$results  $step: $verdict${detail:+ — $detail}
"
done

printf '\n=== ios-gate summary (commit %s, tree %s) ===\n%s' "$head_sha" "$tree_sha" "$results"

if [ "$failed" -ne 0 ]; then
    echo "ios-gate: FAILED"
    exit 1
fi
if [ -n "$only" ]; then
    echo "ios-gate: PASS with $skipped skipped, requested steps only; a partial run writes no receipt"
    exit 0
fi
if [ "$(git rev-parse HEAD)" != "$head_sha" ] || [ -n "$(git status --porcelain)" ]; then
    echo "ios-gate: every step passed, but HEAD moved or the working tree changed during the run; no receipt:"
    git status --porcelain
    exit 1
fi
mkdir -p "$ROOT/.gates/ios"
{
    echo "stapel-kmp ios-gate receipt"
    echo "result: PASS with $skipped skipped"
    echo "skipped: $skipped"
    echo "commit: $head_sha"
    echo "tree: $tree_sha"
    echo "clean: yes"
    echo "date: $(date -u '+%Y-%m-%dT%H:%M:%SZ')"
    echo "xcode: $xcode_version"
    echo "simulator-runtimes: $runtimes"
    echo "jdk: $jdk_version"
    echo "steps:"
    printf '%s' "$results"
} >"$receipt.tmp"
mv "$receipt.tmp" "$receipt"
echo "ios-gate: PASS with $skipped skipped, receipt $receipt"
echo "A push to main also needs this line in the commit message: $("$0" --trailer)"

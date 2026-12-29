#!/usr/bin/env bash
# iOS launch-and-deep-link smoke of shop-mobile on a simulator.
#
#   samples/shop-mobile/scripts/ios-smoke.sh [<simulator udid>]
#   samples/shop-mobile/scripts/ios-smoke.sh --uitest [<simulator udid>]   # + the XCUITest suite
#   samples/shop-mobile/scripts/ios-smoke.sh --push [<simulator udid>]     # + the push walk (PushUITests)
#   samples/shop-mobile/scripts/ios-smoke.sh --chat [<simulator udid>]     # + ChatUITests: screenshots of the
#       permission sheet after sign-in, home in the build's skin and the chat tab, against the combined stand
#       (SHOP_STAND_URL, default http://127.0.0.1:18791/; samples/shop-mobile/stand/stand.sh up)
#
# Builds iosApp with xcodebuild for the simulator (the Xcode build phase runs
# :shared:embedAndSignAppleFrameworkForXcode), boots the simulator, installs and launches the app,
# waits for the app's log markers (stapel.app.ready, stapel.nav <id>), opens a deep link and waits
# for stapel.link <destination id> opened, and saves a screenshot. The markers are read from the app's own marker
# file in its data container (launch argument -stapelLogFile) and from the unified log; an app that
# exits or crashes while a marker is awaited fails at once, with diagnose.log (marker file, crash
# report, `log show`) and failure.png. Artifacts in samples/shop-mobile/build/ios-smoke.
#
# iOS may not answer the app's notification settings query: an iOS 27.0 simulator was seen silent for 11 and
# 21 minutes after a boot, and a restart begins that anew. The start-up marker must come either way (the app
# says `notifications=Unknown` past its own limit), but the run passes only on a real answer: while there is
# none, the app is launched again every 2 minutes for at most IOS_SMOKE_ANSWER_SECONDS (default 1800). The
# simulator is never restarted for it. The UI suites come after that answer: the sheet they walk needs it.
# The app is signed ad hoc ("Sign to Run Locally", no team) so it has a Keychain on the simulator.
#
# --uitest then uninstalls the app (a fresh install: no Keychain item, no install marker) and runs the
# iosAppUITests target with `xcodebuild test`: fresh-install sign-in without a notice, the mock-code
# sign-in against the stand, a system deep link through the "Open in …?" prompt, the edge-swipe back,
# the Keychain vault across relaunches and its wipe on sign-out. It needs a local auth stand at
# SHOP_STAND_URL (default http://127.0.0.1:18791/, the combined stand: stand/stand.sh up; or the auth stand, bricks/auth/e2e/stand/stand.sh up).
# --push then runs PushUITests on a fresh install: sign-in, the person turns push on (the system prompt,
# "Allow"), the app goes to the background, `xcrun simctl push` delivers a notification whose data.url is
# the order's deep link, the test taps the banner in SpringBoard and lands on the order; then a push in the
# foreground. The test and this script meet through a handshake directory on the host. Afterwards the
# app's markers must show `stapel.push received … fg=true` and `stapel.push opened … link=opened`.
# Needs DEVELOPER_DIR (default /Applications/Xcode.app/Contents/Developer).
set -euo pipefail
export DEVELOPER_DIR="${DEVELOPER_DIR:-/Applications/Xcode.app/Contents/Developer}"
HERE="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$HERE/build/ios-smoke"
DERIVED="$OUT/derived"
BUNDLE_ID="io.github.usestapel.sample.shop"
LINK="${SHOP_SMOKE_LINK:-shopmobile://app/orders/42}"
# The destination id the app logs for LINK (it never logs the address).
LINK_TARGET="${SHOP_SMOKE_LINK_TARGET:-shop.order}"
mkdir -p "$OUT"
UITEST=0
PUSH=0
CHAT=0
if [[ "${1:-}" == "--uitest" ]]; then UITEST=1; shift; fi
if [[ "${1:-}" == "--push" ]]; then PUSH=1; shift; fi
if [[ "${1:-}" == "--chat" ]]; then CHAT=1; shift; fi
STAND_URL="${SHOP_STAND_URL:-http://127.0.0.1:18791/}"
SIGN=(CODE_SIGN_IDENTITY=- CODE_SIGN_STYLE=Manual DEVELOPMENT_TEAM=)

# IOS_SMOKE_RUNTIME=newest (default) | oldest: which installed iOS runtime's iPhone to use when no UDID
# is given (the oldest-runtime CI job runs the app on the oldest runtime the runner has).
UDID="${1:-}"
if [[ -z "$UDID" ]]; then
    UDID="$(xcrun simctl list devices available -j | IOS_SMOKE_RUNTIME="${IOS_SMOKE_RUNTIME:-newest}" python3 -c '
import json,os,re,sys
d=json.load(sys.stdin)["devices"]
def ver(rt): return [int(x) for x in re.findall(r"\d+", rt.rsplit("iOS", 1)[-1])]
rts=sorted((rt for rt in d if ".iOS-" in rt), key=ver, reverse=os.environ["IOS_SMOKE_RUNTIME"] != "oldest")
for rt in rts:
    for x in d[rt]:
        if x["name"].startswith("iPhone"): print(x["udid"]); sys.exit()')"
fi
RUNTIME="$(xcrun simctl list devices -j | python3 -c '
import json,sys
for rt,devs in json.load(sys.stdin)["devices"].items():
    for x in devs:
        if x["udid"] == sys.argv[1]: print(rt.rsplit(".", 1)[-1], x["name"])' "$UDID")"
echo "[ios-smoke] simulator $UDID ($RUNTIME)"
echo "$RUNTIME" >"$OUT/runtime.txt"

# Booted before the build: the minutes in which a fresh boot may not serve notification settings pass meanwhile.
xcrun simctl boot "$UDID" 2>/dev/null || true
echo "[ios-smoke] xcodebuild"
xcodebuild -project "$HERE/iosApp/iosApp.xcodeproj" -scheme iosApp -configuration Debug \
    -sdk iphonesimulator -destination "id=$UDID" -derivedDataPath "$DERIVED" \
    "${SIGN[@]}" build >"$OUT/xcodebuild.log" 2>&1 || { tail -40 "$OUT/xcodebuild.log"; exit 1; }
APP="$(find "$DERIVED/Build/Products" -maxdepth 2 -name 'ShopMobile.app' | head -1)"
[[ -d "$APP" ]] || { echo "[ios-smoke] no ShopMobile.app built"; exit 1; }
# The app is built for the project's deployment target (the iOS floor; checkIosFloor keeps it there).
FLOOR="$(sed -n 's/.*IPHONEOS_DEPLOYMENT_TARGET = \([0-9.]*\);.*/\1/p' "$HERE/iosApp/iosApp.xcodeproj/project.pbxproj" | sort -u)"
MINOS="$(otool -l "$APP/ShopMobile" | awk '/LC_BUILD_VERSION/{b=1} b&&/minos/{print $2; exit}')"
echo "[ios-smoke] deployment target $FLOOR, app binary minos $MINOS"
[[ "$MINOS" == "$FLOOR" ]] || { echo "[ios-smoke] the app binary's minos ($MINOS) is not the deployment target ($FLOOR)"; exit 1; }

xcrun simctl bootstatus "$UDID" -b >/dev/null
xcrun simctl terminate "$UDID" "$BUNDLE_ID" 2>/dev/null || true
xcrun simctl install "$UDID" "$APP"

LOG="$OUT/app.log"
MARKERS_NAME="stapel-smoke.log"
DATA="$(xcrun simctl get_app_container "$UDID" "$BUNDLE_ID" data)"
MARKERS="$DATA/Documents/$MARKERS_NAME"
rm -f "$MARKERS" "$OUT"/*.png "$OUT/markers.log" "$OUT/diagnose.log"
: >"$LOG"
# Two channels for the app's markers: the app's own marker file in its data container (-stapelLogFile;
# deterministic) and the unified log (informative; its filtering differs between simulator runtimes).
# Every wait reads both; the summary says which channel delivered.
xcrun simctl spawn "$UDID" log stream --level info --style compact \
    --predicate 'process == "ShopMobile" AND eventMessage CONTAINS "stapel."' >"$LOG" 2>&1 &
STREAM=$!
trap 'kill $STREAM 2>/dev/null || true' EXIT
sleep 2

app_pid() { sed -n 's/^.*: \([0-9][0-9]*\)$/\1/p' "$OUT/launch.txt" | tail -1; }
alive() { # the launched process still runs
    # The list is read whole before grep: under pipefail, `launchctl list | grep -q` fails whenever grep
    # matches early and the writer dies of SIGPIPE, which reported a running app as gone.
    local pid list; pid="$(app_pid)"
    [[ -n "$pid" ]] || return 1
    list="$(xcrun simctl spawn "$UDID" launchctl list 2>/dev/null)" || return 1
    grep -q "^$pid[[:space:]].*$BUNDLE_ID" <<<"$list"
}
diagnose() { # what the app did, when a marker did not come (never fails itself)
    set +e +o pipefail
    local reports=~/Library/Logs/DiagnosticReports latest
    latest="$(ls -t "$reports" 2>/dev/null | grep -i shopmobile | head -1)"
    {
        echo "== launch: $(tr '\n' ' ' <"$OUT/launch.txt")"
        echo "== process alive: $(alive && echo yes || echo NO)"
        echo "== marker file $MARKERS:"; cat "$MARKERS" 2>/dev/null || echo "(absent)"
        echo "== latest crash report: ${latest:-(none)}"
        [[ -n "$latest" ]] && head -c 6000 "$reports/$latest" && echo
        echo "== log show (process ShopMobile, last 4 min, info+debug):"
        xcrun simctl spawn "$UDID" log show --last 4m --info --debug --style compact \
            --predicate 'process == "ShopMobile"' 2>&1 | tail -200
    } >"$OUT/diagnose.log" 2>&1
    xcrun simctl io "$UDID" screenshot "$OUT/failure.png" >/dev/null 2>&1
    sed -n '1,/^== log show/p' "$OUT/diagnose.log" | head -60 | cut -c1-300 | sed 's/^/[ios-smoke] diag: /'
    grep -E 'stapel|Exception|Terminating|fault|error' "$OUT/diagnose.log" | grep -v '^== ' | tail -40 | cut -c1-300 | sed 's/^/[ios-smoke] diag log: /'
    set -e -o pipefail
}
seen() { grep -qF "$1" "$MARKERS" 2>/dev/null || grep -qF "$1" "$LOG"; }
wait_for() { # literal seconds
    for _ in $(seq 1 "$2"); do
        if seen "$1"; then
            echo "[ios-smoke] '$1' (marker file: $(grep -qF "$1" "$MARKERS" 2>/dev/null && echo yes || echo no), unified log: $(grep -qF "$1" "$LOG" && echo yes || echo no))"
            return 0
        fi
        # A crash at start fails at once, not after the timeout.
        if ! alive; then sleep 1; seen "$1" && continue; echo "[ios-smoke] the app is not running (crashed or exited) while waiting for '$1'"; diagnose; return 1; fi
        sleep 1
    done
    echo "[ios-smoke] '$1' did not appear within $2 s"; diagnose; return 1
}

permission_markers() { grep -hs 'shop.permissions notifications=' "$MARKERS" "$LOG" || true; }
answered_marker() { # the first marker that carries a real answer of iOS; fails without one
    local all; all="$(permission_markers | grep -v 'notifications=Unknown')" || return 1
    head -1 <<<"$all"
}
no_misconfigured_kind() {
    local bad; bad="$(permission_markers | grep 'Misconfigured')" || return 0
    head -1 <<<"$bad"; echo "[ios-smoke] a permission kind is misconfigured"; return 1
}
LAUNCHES=0
require_real_answer() { # iOS has answered the notification settings query in a launch of this run
    local limit="${IOS_SMOKE_ANSWER_SECONDS:-1800}" started=$SECONDS relaunched=$SECONDS answer
    until answer="$(answered_marker)"; do
        if ! alive; then
            sleep 1; ! answered_marker >/dev/null || continue
            echo "[ios-smoke] the app is not running (crashed or exited) while iOS was silent"; diagnose; return 1
        fi
        if ((SECONDS - started >= limit)); then
            echo "[ios-smoke] iOS did not answer the notification settings query in $LAUNCHES launches, $((SECONDS - started)) s after the first checks."
            echo "[ios-smoke] The app is not the cause: it reported 'Unknown' and went on. The simulator $UDID ($RUNTIME) does not serve notification settings, which lasts for minutes after a boot: leave it booted (do not restart it) and run again."
            diagnose; return 1
        fi
        if ((SECONDS - relaunched >= ${IOS_SMOKE_RELAUNCH_SECONDS:-120})); then
            relaunched=$SECONDS
            xcrun simctl terminate "$UDID" "$BUNDLE_ID" 2>/dev/null || true
            xcrun simctl launch "$UDID" "$BUNDLE_ID" -stapelLogFile "$MARKERS_NAME" >>"$OUT/launch.txt"
            LAUNCHES=$((LAUNCHES + 1))
            echo "[ios-smoke] iOS is silent on the notification settings for $((SECONDS - started)) s (limit $limit s); launch $LAUNCHES"
        fi
        sleep 2
    done
    echo "[ios-smoke] a real answer of iOS after $LAUNCHES launches: $answer"
}

echo "[ios-smoke] launch"
xcrun simctl launch "$UDID" "$BUNDLE_ID" -stapelLogFile "$MARKERS_NAME" >"$OUT/launch.txt"
LAUNCHES=1
wait_for 'stapel.app.ready' 120
wait_for 'stapel.nav ' 30
# The permissions layer reads every kind the app asks at start: none may be Misconfigured (a missing
# Info.plist usage string or bundle id), which would refuse the prompt instead of showing it.
wait_for 'shop.permissions notifications=' 30
no_misconfigured_kind
grep -h 'shop.permissions notifications=' "$MARKERS" 2>/dev/null | head -1 | sed 's/^/[ios-smoke] marker: /'
xcrun simctl io "$UDID" screenshot "$OUT/launched.png" >/dev/null

echo "[ios-smoke] system link $LINK (expect the system's open-in-app prompt)"
xcrun simctl openurl "$UDID" "$LINK"
sleep 3
xcrun simctl io "$UDID" screenshot "$OUT/os-link-prompt.png" >/dev/null
if seen "stapel.link "; then echo "[ios-smoke] the system delivered the link without a prompt"; fi

echo "[ios-smoke] relaunch with the link as a launch argument (the app's URL entry point)"
xcrun simctl terminate "$UDID" "$BUNDLE_ID" 2>/dev/null || true
xcrun simctl launch "$UDID" "$BUNDLE_ID" -stapelLogFile "$MARKERS_NAME" -stapelOpenUrl "$LINK" >>"$OUT/launch.txt"
LAUNCHES=$((LAUNCHES + 1))
wait_for "stapel.link $LINK_TARGET opened" 60
sleep 2
xcrun simctl io "$UDID" screenshot "$OUT/deep-link.png" >/dev/null
require_real_answer
no_misconfigured_kind
cp "$MARKERS" "$OUT/markers.log"
grep -E 'stapel\.(app|nav|link)' "$OUT/markers.log" | sed 's/^/[ios-smoke] marker: /'
if grep -h 'stapel.session: vault' "$OUT/markers.log" "$LOG"; then echo "[ios-smoke] the token vault failed"; exit 1; fi
echo "[ios-smoke] OK — artifacts in $OUT"

keep_uitest_markers() { # the app's log records during the suite (launch argument -stapelLogFile)
    local data
    data="$(xcrun simctl get_app_container "$UDID" "$BUNDLE_ID" data 2>/dev/null)" || return 0
    cp "$data/Documents/uitest-markers.log" "$OUT/uitest-markers.log" 2>/dev/null || true
    grep -h 'stapel.link' "$OUT/uitest-markers.log" 2>/dev/null | sed 's/^/[ios-smoke] uitest marker: /' || true
}

if [[ $UITEST == 1 ]]; then
    echo "[ios-smoke] XCUITest against the stand at $STAND_URL (fresh install)"
    xcrun simctl terminate "$UDID" "$BUNDLE_ID" 2>/dev/null || true
    xcrun simctl uninstall "$UDID" "$BUNDLE_ID"
    rm -rf "$OUT/uitest.xcresult"
    # Safari's first launch on a fresh simulator runs its one-time setup, which on a loaded CI runner outlasts
    # XCUITest's launch timeout ("Failed to launch com.apple.mobilesafari: Timed out"). Launched and quit once
    # here (simctl waits for it), the suite's own launch of Safari is an ordinary one.
    t0=$SECONDS
    xcrun simctl launch "$UDID" com.apple.mobilesafari >/dev/null
    xcrun simctl terminate "$UDID" com.apple.mobilesafari 2>/dev/null || true
    echo "[ios-smoke] Safari first launch (setup before the suite): $((SECONDS - t0)) s"
    TEST_RUNNER_STAPEL_STAND_URL="$STAND_URL" xcodebuild -project "$HERE/iosApp/iosApp.xcodeproj" -scheme iosApp \
        -configuration Debug -sdk iphonesimulator -destination "id=$UDID" -derivedDataPath "$DERIVED" \
        -resultBundlePath "$OUT/uitest.xcresult" "${SIGN[@]}" test >"$OUT/uitest.log" 2>&1 \
        || { keep_uitest_markers; grep -E "error|failed|Test Case" "$OUT/uitest.log" | tail -40; exit 1; }
    keep_uitest_markers
    grep -E "Test Case .*(passed|failed)" "$OUT/uitest.log" | sed 's/^/[ios-smoke] /'
    echo "[ios-smoke] XCUITest OK — result bundle $OUT/uitest.xcresult"
fi

push_payload() { # $1 = message id; the shape stapel-notifications sends (docs/push.json v1) as APNs delivers it
    cat <<JSON
{"Simulator Target Bundle": "$BUNDLE_ID",
 "aps": {"alert": {"title": "Order shipped", "body": "Order 42 is on its way"}, "sound": "default", "thread-id": "system", "badge": 1},
 "gcm.message_id": "$1", "v": "1", "notification_id": "00000000-0000-4000-8000-0000000000$2",
 "notification_type": "order_shipped", "group": "system", "badge": "1", "url": "shopmobile://app/orders/42"}
JSON
}

if [[ $PUSH == 1 ]]; then
    echo "[ios-smoke] push walk against the stand at $STAND_URL (fresh install)"
    HS="$OUT/push-handshake"
    rm -rf "$HS" "$OUT/push.xcresult"; mkdir -p "$HS"
    xcrun simctl terminate "$UDID" "$BUNDLE_ID" 2>/dev/null || true
    xcrun simctl uninstall "$UDID" "$BUNDLE_ID"
    TEST_RUNNER_STAPEL_STAND_URL="$STAND_URL" TEST_RUNNER_STAPEL_PUSH_HANDSHAKE="$HS" xcodebuild -project "$HERE/iosApp/iosApp.xcodeproj" \
        -scheme iosApp -configuration Debug -sdk iphonesimulator -destination "id=$UDID" -derivedDataPath "$DERIVED" \
        -only-testing:iosAppUITests/PushUITests -resultBundlePath "$OUT/push.xcresult" "${SIGN[@]}" test >"$OUT/push.log" 2>&1 &
    TEST=$!
    n=0
    for step in background foreground; do
        while [[ ! -f "$HS/$step.ready" ]] && kill -0 $TEST 2>/dev/null; do sleep 1; done
        [[ -f "$HS/$step.ready" ]] || break
        n=$((n + 1))
        push_payload "kp-$step" "0$n" >"$HS/$step.apns"
        xcrun simctl push "$UDID" "$BUNDLE_ID" "$HS/$step.apns"
        echo "[ios-smoke] pushed ($step)"
        touch "$HS/$step.sent"
    done
    status=0; wait $TEST || status=$?
    data="$(xcrun simctl get_app_container "$UDID" "$BUNDLE_ID" data 2>/dev/null || true)"
    cp "$data/Documents/push-markers.log" "$OUT/push-markers.log" 2>/dev/null || true
    grep -h 'stapel\.\(push\|link\)' "$OUT/push-markers.log" 2>/dev/null | sed 's/^/[ios-smoke] push marker: /' || true
    grep -E "Test Case .*(passed|failed|skipped)" "$OUT/push.log" | sed 's/^/[ios-smoke] /'
    if [[ $status != 0 ]]; then grep -E "error|failed" "$OUT/push.log" | tail -30; exit 1; fi
    grep -q "Test Case .*PushUITests.*passed" "$OUT/push.log" || { echo "[ios-smoke] PushUITests did not pass (skipped?)"; exit 1; }
    grep -q 'stapel.push opened order_shipped link=opened' "$OUT/push-markers.log" || { echo "[ios-smoke] no 'stapel.push opened … link=opened' marker"; exit 1; }
    grep -q 'stapel.push received order_shipped fg=true' "$OUT/push-markers.log" || { echo "[ios-smoke] no foreground 'stapel.push received' marker"; exit 1; }
    echo "[ios-smoke] push walk OK — result bundle $OUT/push.xcresult"
fi

if [[ $CHAT == 1 ]]; then
    echo "[ios-smoke] ChatUITests against the combined stand at $STAND_URL (fresh install)"
    SHOTS="$OUT/chat-shots"
    rm -rf "$SHOTS" "$OUT/chat.xcresult"; mkdir -p "$SHOTS"
    xcrun simctl terminate "$UDID" "$BUNDLE_ID" 2>/dev/null || true
    xcrun simctl uninstall "$UDID" "$BUNDLE_ID"
    TEST_RUNNER_STAPEL_STAND_URL="$STAND_URL" TEST_RUNNER_STAPEL_SHOTS="$SHOTS" xcodebuild -project "$HERE/iosApp/iosApp.xcodeproj" \
        -scheme iosApp -configuration Debug -sdk iphonesimulator -destination "id=$UDID" -derivedDataPath "$DERIVED" \
        -only-testing:iosAppUITests/ChatUITests -resultBundlePath "$OUT/chat.xcresult" "${SIGN[@]}" test >"$OUT/chat.log" 2>&1 \
        || { grep -E "error|failed" "$OUT/chat.log" | tail -30; exit 1; }
    grep -q "Test Case .*ChatUITests.*passed" "$OUT/chat.log" || { echo "[ios-smoke] ChatUITests did not pass (skipped?)"; exit 1; }
    cat "$SHOTS/ios-bar.txt" | sed 's/^/[ios-smoke] /'
    echo "[ios-smoke] chat screenshots in $SHOTS"
fi

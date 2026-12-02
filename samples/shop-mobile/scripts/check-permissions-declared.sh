#!/usr/bin/env bash
# The declarations the permissions layer needs for exactly the kinds the app asks (ShopChat.kt,
# shopPermissionsModule: notifications, microphone, photos.pick): without one the layer answers a named
# `Misconfigured` instead of a prompt. Checks the BUILT Android app's merged manifest and iosApp's Info.plist.
#
#   ./gradlew :androidApp:assembleDebug && scripts/check-permissions-declared.sh
set -euo pipefail
cd "$(dirname "$0")/.."
fail=0
manifest="$(find androidApp/build/intermediates -path '*debug*' -name AndroidManifest.xml -path '*merged_manifest*' 2>/dev/null | head -n 1)"
[[ -n "$manifest" ]] || { echo "check-permissions-declared: no merged debug manifest (assembleDebug first)" >&2; exit 1; }
for p in android.permission.POST_NOTIFICATIONS android.permission.RECORD_AUDIO; do
    grep -q "android:name=\"$p\"" "$manifest" || { echo "check-permissions-declared: $manifest lacks $p" >&2; fail=1; }
done
# photos.pick: the system picker, no declaration on either platform; notifications on iOS: none.
plutil -extract NSMicrophoneUsageDescription raw iosApp/iosApp/Info.plist >/dev/null 2>&1 \
    || { echo "check-permissions-declared: iosApp/iosApp/Info.plist lacks NSMicrophoneUsageDescription" >&2; fail=1; }
[[ "$fail" = 0 ]] && echo "check-permissions-declared: ok (android: POST_NOTIFICATIONS RECORD_AUDIO; ios: NSMicrophoneUsageDescription)"
exit "$fail"

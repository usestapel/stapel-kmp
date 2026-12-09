# shellcheck shell=sh
# Toolchain for this shell only: `source scripts/env.sh`. Changes nothing global
# (no xcode-select, no java_home registration). Override any variable by
# exporting it before sourcing.
if [ -z "${JAVA_HOME:-}" ] || ! "$JAVA_HOME/bin/java" -version 2>&1 | grep -q 'version "21'; then
    if command -v brew >/dev/null 2>&1 && [ -d "$(brew --prefix openjdk@21 2>/dev/null)/libexec/openjdk.jdk" ]; then
        JAVA_HOME="$(brew --prefix openjdk@21)/libexec/openjdk.jdk/Contents/Home"
    elif [ -x /usr/libexec/java_home ] && /usr/libexec/java_home -v 21 >/dev/null 2>&1; then
        JAVA_HOME="$(/usr/libexec/java_home -v 21)"
    fi
fi
export JAVA_HOME
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
if [ "$(uname -s)" = "Darwin" ]; then
    export DEVELOPER_DIR="${DEVELOPER_DIR:-/Applications/Xcode.app/Contents/Developer}"
fi
# wasmJs browser tests and the web smoke drive a headless Chrome (119+). Without CHROME_BIN, take the
# newest Playwright-installed headless shell (`npx playwright install chromium-headless-shell`), then a
# system Chrome or Chromium.
if [ -z "${CHROME_BIN:-}" ]; then
    for candidate in \
        "$(find "$HOME/Library/Caches/ms-playwright" "$HOME/.cache/ms-playwright" -path '*chromium_headless_shell-*' -name headless_shell -type f 2>/dev/null | sort -V | tail -n 1)" \
        "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome" \
        "$(command -v google-chrome 2>/dev/null)" \
        "$(command -v chromium 2>/dev/null)"; do
        if [ -n "$candidate" ] && [ -x "$candidate" ]; then
            CHROME_BIN="$candidate"
            break
        fi
    done
fi
if [ -n "${CHROME_BIN:-}" ]; then
    export CHROME_BIN
fi

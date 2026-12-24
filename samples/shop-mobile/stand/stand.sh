#!/usr/bin/env bash
# The reference app's combined stand: ONE backend serving every service the sample talks to (auth,
# profiles, cdn, chat with stapel-realtime's socket), because the app reaches each service through
# `environment.endpoint(...)` of one base URL. Scaffolded by stapel-tools from PyPI
# (--type minimal --modules auth profiles cdn chat), run natively under daphne (HTTP and the WebSocket
# routes in one process, the in-memory channel layer of the minimal scaffold), prototype posture (mock
# OTP), loopback only. The brick stands (bricks/<brick>/e2e/stand) each serve one brick; this one serves
# the assembly.
#
#   samples/shop-mobile/stand/stand.sh up       # scaffold (once), install, check, migrate, sync languages, start
#   samples/shop-mobile/stand/stand.sh status
#   samples/shop-mobile/stand/stand.sh down     # stop only the process this script started (pid file)
#   samples/shop-mobile/stand/stand.sh purge    # down + delete the stand directory this script created
#
# Then (samples/shop-mobile):
#   ./gradlew :shared:jvmTest :shared:iosSimulatorArm64Test -Pstapel.walk.chatBaseUrl=http://127.0.0.1:18791/
#
# Environment:
#   SHOP_STAND_PORT=<port>           listen there instead of 18791 (a second stand beside a running one)
#   SHOP_STAND_ACCESS_SECONDS=<n>    short-token mode: access tokens live <n> seconds (refresh tokens as
#                                    usual). SessionRefreshWalkTest needs it (5 is what it was written for);
#                                    on a stand without it the walk prints why and skips. Read at `up`:
#                                    `down`, then `up` again to switch modes.
#   SHOP_STAND_PYTHON=<python>       the interpreter of the venvs (python3.12)
set -euo pipefail

TOOLS_VERSION="0.89.1"
# The backends: the pinned contracts where pinned (contracts/*/pin.json: auth, profiles 0.23.3,
# cdn 0.31.3, chat 0.19.1) with the floors stapel-chat 0.19.1 declares (stapel-realtime 0.2.4, stapel-core
# 0.105.0), which the other pinned releases admit.
CHAT_VERSION="0.19.1"
AUTH_VERSION="$(sed -n 's/^ *"version": "\([^"]*\)".*/\1/p' "$(dirname "$0")/../../../contracts/auth/pin.json")"
: "${AUTH_VERSION:?no version in contracts/auth/pin.json}"
PROFILES_VERSION="0.23.3"
CDN_VERSION="0.31.3"
CORE_VERSION="0.105.0"
REALTIME_VERSION="0.2.4"
PYTHON="${SHOP_STAND_PYTHON:-python3.12}"
HERE="$(cd "$(dirname "$0")" && pwd)"
STAND="$(cd "$HERE/.." && pwd)/build/stand"
PROJECT="$STAND/shopstand"
PORT="${SHOP_STAND_PORT:-18791}"

log() { printf '[shop-stand] %s\n' "$*" >&2; }

scaffold() {
    if [[ ! -x "$STAND/tools-venv/bin/stapel-create-project" ]]; then
        log "creating the stapel-tools $TOOLS_VERSION venv"
        mkdir -p "$STAND"
        "$PYTHON" -m venv "$STAND/tools-venv"
        "$STAND/tools-venv/bin/pip" install -q "stapel-tools==$TOOLS_VERSION"
    fi
    if [[ ! -f "$PROJECT/manage.py" ]]; then
        log "scaffolding the project (--type minimal --modules auth profiles cdn chat --posture prototype)"
        (cd "$STAND" && "$STAND/tools-venv/bin/stapel-create-project" shopstand \
            --type minimal --title Shop --url "http://127.0.0.1:$PORT" \
            --company-name Example --company-email stand@example.com \
            --modules auth profiles cdn chat --auth-model public --auth-kinds email \
            --posture prototype --no-git --output-dir . >"$STAND/scaffold.log" 2>&1)
    fi
    local wanted="chat=$CHAT_VERSION auth=$AUTH_VERSION profiles=$PROFILES_VERSION cdn=$CDN_VERSION core=$CORE_VERSION realtime=$REALTIME_VERSION"
    if [[ ! -x "$PROJECT/.venv/bin/daphne" || "$(cat "$STAND/installed.txt" 2>/dev/null)" != "$wanted" ]]; then
        log "installing ($wanted)"
        # The scaffold's registry may cap a library below the pinned contract: the stand moves the lines
        # it proves to exact versions and changes nothing else.
        sed -E -i '' \
            -e "s/^stapel-chat(\[[a-z,]+\])?[<>=!~].*/stapel-chat\1==$CHAT_VERSION/" \
            -e "s/^stapel-auth(\[[a-z,]+\])?[<>=!~].*/stapel-auth\1==$AUTH_VERSION/" \
            -e "s/^stapel-profiles(\[[a-z,]+\])?[<>=!~].*/stapel-profiles\1==$PROFILES_VERSION/" \
            -e "s/^stapel-cdn(\[[a-z,]+\])?[<>=!~].*/stapel-cdn\1==$CDN_VERSION/" \
            -e "s/^stapel-core(\[[a-z,]+\])?[<>=!~].*/stapel-core\1==$CORE_VERSION/" \
            -e "s/^stapel-realtime(\[[a-z,]+\])?[<>=!~].*/stapel-realtime\1==$REALTIME_VERSION/" \
            "$PROJECT/requirements.txt"
        [[ -x "$PROJECT/.venv/bin/python" ]] || "$PYTHON" -m venv "$PROJECT/.venv"
        "$PROJECT/.venv/bin/pip" install -q -r "$PROJECT/requirements.txt" >"$STAND/pip.log" 2>&1 \
            || { log "pip install failed; see $STAND/pip.log"; exit 1; }
        echo "$wanted" >"$STAND/installed.txt"
    fi
    cp "$HERE/stand_settings.py" "$HERE/stand_urls.py" "$PROJECT/"
}

pidfile() { echo "$STAND/shop.pid"; }
running() { [[ -f "$(pidfile)" ]] && kill -0 "$(cat "$(pidfile)")" 2>/dev/null; }

start() {
    if running; then log "already running (pid $(cat "$(pidfile)"))"; return; fi
    if lsof -nP -iTCP:"$PORT" -sTCP:LISTEN >/dev/null 2>&1; then
        log "port $PORT is taken by a process this script did not record; not starting"; exit 1
    fi
    export DJANGO_SETTINGS_MODULE=stand_settings
    log "checking, migrating, syncing the language catalogue"
    # The chat backend refuses a deployment that cannot serve its socket (stapel_chat.E010-E014): check first.
    (cd "$PROJECT" && .venv/bin/python manage.py check >"$STAND/check.log" 2>&1) \
        || { log "manage.py check failed; see $STAND/check.log"; exit 1; }
    (cd "$PROJECT" && .venv/bin/python manage.py migrate --noinput >"$STAND/migrate.log" 2>&1)
    (cd "$PROJECT" && .venv/bin/python manage.py sync_languages >"$STAND/languages.log" 2>&1)
    if [[ -n "${SHOP_STAND_ACCESS_SECONDS:-}" ]]; then
        [[ "$SHOP_STAND_ACCESS_SECONDS" =~ ^[1-9][0-9]*$ ]] || { log "SHOP_STAND_ACCESS_SECONDS must be a positive whole number"; exit 1; }
        log "short-token mode: access tokens live ${SHOP_STAND_ACCESS_SECONDS}s"
        export SHOP_STAND_ACCESS_SECONDS
    fi
    log "starting (daphne) on 127.0.0.1:$PORT"
    (cd "$PROJECT" && nohup .venv/bin/daphne -b 127.0.0.1 -p "$PORT" config.asgi:application \
        </dev/null >"$STAND/server.log" 2>&1 & echo $! >"$(pidfile)") >/dev/null 2>&1
    for _ in $(seq 1 60); do
        if curl -fsS "http://127.0.0.1:$PORT/profiles/api/v1/languages/" >/dev/null 2>&1 \
            && curl -fsS "http://127.0.0.1:$PORT/auth/api/v1/capabilities/" >/dev/null 2>&1; then
            lsof -t -nP -iTCP:"$PORT" -sTCP:LISTEN | head -1 >"$(pidfile)"
            log "ready (pid $(cat "$(pidfile)"))"; return
        fi
        sleep 0.5
    done
    log "did not become ready; see $STAND/server.log"; exit 1
}

stop() {
    if running; then kill "$(cat "$(pidfile)")"; log "stopped (pid $(cat "$(pidfile)"))"; fi
    rm -f "$(pidfile)"
}

case "${1:-}" in
    up)
        scaffold
        start
        "$PROJECT/.venv/bin/pip" show stapel-chat stapel-realtime stapel-auth stapel-profiles stapel-cdn stapel-core daphne channels \
            | grep -E '^(Name|Version):' >"$STAND/versions.txt"
        cat "$STAND/versions.txt" >&2
        ;;
    down) stop ;;
    status) if running; then echo "running pid $(cat "$(pidfile)")"; else echo "stopped"; fi ;;
    purge) stop; rm -rf "$STAND" ;;
    *) echo "usage: $0 {up|down|status|purge}" >&2; exit 2 ;;
esac

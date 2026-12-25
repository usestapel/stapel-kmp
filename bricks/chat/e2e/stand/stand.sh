#!/usr/bin/env bash
# The chat end-to-end stand: a backend scaffolded by stapel-tools from PyPI with auth and chat (which brings
# stapel-realtime), run natively (no Docker) under daphne, the ASGI server that serves the WebSocket routes,
# in prototype posture (mock OTP). One process per instance, so the in-memory channel layer the minimal
# scaffold configures is enough (no redis).
#
#   bricks/chat/e2e/stand/stand.sh up       # scaffold (once), install, migrate, start both instances
#   bricks/chat/e2e/stand/stand.sh status   # pids, ports
#   bricks/chat/e2e/stand/stand.sh down     # stop only the processes this script started (pid files)
#   bricks/chat/e2e/stand/stand.sh purge    # down + delete the stand directory this script created
#
# Two instances of the same project, each with its own SQLite file:
#   main   127.0.0.1:${CHAT_STAND_PORT:-18781}  replay window 5 (MAX_REPLAY), server heartbeat 25 s
#   short  127.0.0.1:${CHAT_SHORT_PORT:-18782}  the same plus a 5-second access token and a 2-second
#                                               heartbeat (an accepted socket is closed 4401 at the first
#                                               tick after its token's exp)
#
# Then: ./gradlew :stapel-chat-e2e:jvmTest :stapel-chat-e2e:iosSimulatorArm64Test \
#           -Pstapel.e2e.baseUrl=http://127.0.0.1:18781/ -Pstapel.e2e.shortBaseUrl=http://127.0.0.1:18782/
set -euo pipefail

TOOLS_VERSION="0.89.1"
# The backends the suite proves (versions.txt records what ran): stapel-chat 0.19.1, the release
# contracts/chat pins (direct conversations, the `viewing` frame, capabilities; sockets close 4401 when
# their token expires), with the floors it declares (stapel-core 0.105.0, stapel-realtime 0.2.4);
# stapel-auth stays on the pinned auth contract (contracts/auth/pin.json), whose release admits core 0.105 (>=0.104.1,<1.0).
CHAT_VERSION="0.19.1"
AUTH_VERSION="$(sed -n 's/^ *"version": "\([^"]*\)".*/\1/p' "$(dirname "$0")/../../../../contracts/auth/pin.json")"
: "${AUTH_VERSION:?no version in contracts/auth/pin.json}"
CORE_VERSION="0.105.0"
REALTIME_VERSION="0.2.4"
PYTHON="${CHAT_PYTHON:-python3.12}"
HERE="$(cd "$(dirname "$0")" && pwd)"
STAND="$(cd "$HERE/.." && pwd)/build/stand"
PROJECT="$STAND/e2echat"
MAIN_PORT="${CHAT_STAND_PORT:-18781}"
SHORT_PORT="${CHAT_SHORT_PORT:-18782}"

log() { printf '[chat-stand] %s\n' "$*" >&2; }

scaffold() {
    if [[ ! -x "$STAND/tools-venv/bin/stapel-create-project" ]]; then
        log "creating the stapel-tools $TOOLS_VERSION venv"
        mkdir -p "$STAND"
        "$PYTHON" -m venv "$STAND/tools-venv"
        "$STAND/tools-venv/bin/pip" install -q "stapel-tools==$TOOLS_VERSION"
    fi
    if [[ ! -f "$PROJECT/manage.py" ]]; then
        log "scaffolding the project (--type minimal --modules auth chat --posture prototype)"
        (cd "$STAND" && "$STAND/tools-venv/bin/stapel-create-project" e2echat \
            --type minimal --title E2E --url "http://127.0.0.1:$MAIN_PORT" \
            --company-name Example --company-email e2e@example.com \
            --modules auth chat --auth-model public --auth-kinds email \
            --posture prototype --no-git --output-dir . >"$STAND/scaffold.log" 2>&1)
    fi
    local wanted="chat=$CHAT_VERSION auth=$AUTH_VERSION core=$CORE_VERSION realtime=$REALTIME_VERSION"
    if [[ ! -x "$PROJECT/.venv/bin/daphne" || "$(cat "$STAND/installed.txt" 2>/dev/null)" != "$wanted" ]]; then
        log "installing ($wanted)"
        # The scaffold's registry may cap a library below the pinned contract: the stand moves the lines
        # it proves to exact versions and changes nothing else.
        sed -E -i '' \
            -e "s/^stapel-chat(\[[a-z,]+\])?[<>=!~].*/stapel-chat\1==$CHAT_VERSION/" \
            -e "s/^stapel-auth(\[[a-z,]+\])?[<>=!~].*/stapel-auth\1==$AUTH_VERSION/" \
            -e "s/^stapel-core(\[[a-z,]+\])?[<>=!~].*/stapel-core\1==$CORE_VERSION/" \
            -e "s/^stapel-realtime(\[[a-z,]+\])?[<>=!~].*/stapel-realtime\1==$REALTIME_VERSION/" \
            "$PROJECT/requirements.txt"
        [[ -x "$PROJECT/.venv/bin/python" ]] || "$PYTHON" -m venv "$PROJECT/.venv"
        "$PROJECT/.venv/bin/pip" install -q -r "$PROJECT/requirements.txt" >"$STAND/pip.log" 2>&1
        echo "$wanted" >"$STAND/installed.txt"
    fi
    cp "$HERE/e2e_settings.py" "$HERE/e2e_short_settings.py" "$PROJECT/"
}

pidfile() { echo "$STAND/$1.pid"; }

running() {
    local f; f="$(pidfile "$1")"
    [[ -f "$f" ]] && kill -0 "$(cat "$f")" 2>/dev/null
}

start() { # name port settings-module
    local name="$1" port="$2" settings="$3"
    if running "$name"; then log "$name already running (pid $(cat "$(pidfile "$name")"))"; return; fi
    if lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1; then
        log "port $port is taken by a process this script did not record; not starting $name"; exit 1
    fi
    log "checking and migrating $name"
    # The backend refuses a deployment that cannot serve its socket (stapel_chat.E010-E014): check first.
    (cd "$PROJECT" && DJANGO_SETTINGS_MODULE="$settings" .venv/bin/python manage.py check >"$STAND/$name-check.log" 2>&1) \
        || { log "manage.py check failed; see $STAND/$name-check.log"; exit 1; }
    (cd "$PROJECT" && DJANGO_SETTINGS_MODULE="$settings" .venv/bin/python manage.py migrate --noinput >"$STAND/$name-migrate.log" 2>&1)
    log "starting $name (daphne) on 127.0.0.1:$port"
    (cd "$PROJECT" && DJANGO_SETTINGS_MODULE="$settings" nohup .venv/bin/daphne -b 127.0.0.1 -p "$port" \
        config.asgi:application </dev/null >"$STAND/$name.log" 2>&1 & echo $! >"$(pidfile "$name")") >/dev/null 2>&1
    for _ in $(seq 1 60); do
        if curl -fsS "http://127.0.0.1:$port/auth/api/v1/capabilities/" >/dev/null 2>&1; then
            # Record the process that actually listens.
            lsof -t -nP -iTCP:"$port" -sTCP:LISTEN | head -1 >"$(pidfile "$name")"
            log "$name ready (pid $(cat "$(pidfile "$name")"))"; return
        fi
        sleep 0.5
    done
    log "$name did not become ready; see $STAND/$name.log"; exit 1
}

stop() {
    local name="$1" f; f="$(pidfile "$1")"
    if running "$name"; then
        kill "$(cat "$f")"
        log "stopped $name (pid $(cat "$f"))"
    fi
    rm -f "$f"
}

case "${1:-}" in
    up)
        scaffold
        start chat-main "$MAIN_PORT" e2e_settings
        start chat-short "$SHORT_PORT" e2e_short_settings
        "$PROJECT/.venv/bin/pip" show stapel-chat stapel-realtime stapel-auth stapel-core daphne channels \
            | grep -E '^(Name|Version):' >"$STAND/versions.txt"
        cat "$STAND/versions.txt" >&2
        ;;
    down)
        stop chat-main
        stop chat-short
        ;;
    status)
        for n in chat-main chat-short; do
            if running "$n"; then echo "$n running pid $(cat "$(pidfile "$n")")"; else echo "$n stopped"; fi
        done
        ;;
    purge)
        stop chat-main
        stop chat-short
        rm -rf "$STAND"
        ;;
    *)
        echo "usage: $0 {up|down|status|purge}" >&2
        exit 2
        ;;
esac

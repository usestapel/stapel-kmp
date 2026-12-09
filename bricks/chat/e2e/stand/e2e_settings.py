"""Settings of the chat end-to-end stand: the scaffolded project plus what makes the protocol observable."""
from config.settings import *  # noqa: F401,F403
from config.settings import BASE_DIR, STAPEL_AUTH, STAPEL_REALTIME

# Every scenario signs fresh accounts in from 127.0.0.1: short resend cooldown, no guest ceiling.
STAPEL_AUTH = {**STAPEL_AUTH, "OTP_RESEND_COOLDOWN": 2, "ANONYMOUS_RATE_LIMIT_PER_HOUR": 1000}

# A narrow replay window, so "a cursor too old" is a gap of a few messages, not of 500.
STAPEL_REALTIME = {**STAPEL_REALTIME, "MAX_REPLAY": 5}

# One daphne process, sockets and HTTP on the same SQLite file: wait for the writer instead of failing.
DATABASES = {
    "default": {
        "ENGINE": "django.db.backends.sqlite3",
        "NAME": BASE_DIR / "e2e-chat.sqlite3",
        "OPTIONS": {"timeout": 20},
    }
}

ALLOWED_HOSTS = ["127.0.0.1", "localhost"]

# The browser suite (`wasmJsTest`, `WebSessionTest`): a page served by its Karma server at http://localhost:18790
# calls this API at http://localhost:18781 (another origin of the same site) in the web's cookie mode. The
# minimal preset ships no CORS middleware: add it, admit that origin with credentials and the headers the
# client sends, and admit it on both socket origin gates: stapel-realtime's ASGI guard (any handshake that
# carries an Origin) and core's cookie-credential gate (fails closed).
from config.settings import INSTALLED_APPS, MIDDLEWARE  # noqa: E402
from corsheaders.defaults import default_headers  # noqa: E402

WEB_E2E_ORIGIN = "http://localhost:18790"
INSTALLED_APPS = [*INSTALLED_APPS, "corsheaders"]
MIDDLEWARE = ["corsheaders.middleware.CorsMiddleware", *MIDDLEWARE]
CORS_ALLOWED_ORIGINS = [WEB_E2E_ORIGIN]
CORS_ALLOW_CREDENTIALS = True
CORS_ALLOW_HEADERS = [*default_headers, "x-request-id", "x-verification-token", "idempotency-key"]
CORS_EXPOSE_HEADERS = ["x-request-id", "retry-after"]
STAPEL_WS_ALLOWED_ORIGINS = [WEB_E2E_ORIGIN]
STAPEL_REALTIME = {**STAPEL_REALTIME, "ALLOWED_ORIGINS": [*STAPEL_REALTIME.get("ALLOWED_ORIGINS", []), WEB_E2E_ORIGIN]}

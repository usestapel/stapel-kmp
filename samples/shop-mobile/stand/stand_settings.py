"""Settings of the reference app's combined stand: the scaffolded project, loopback, observable media."""
import os

from config.settings import *  # noqa: F401,F403
from config.settings import BASE_DIR, INSTALLED_APPS, MIDDLEWARE, STAPEL_AUTH, STAPEL_REALTIME
from corsheaders.defaults import default_headers

# Walks sign several fresh accounts in from one device id back to back: no resend cooldown, no guest ceiling.
STAPEL_AUTH = {**STAPEL_AUTH, "OTP_RESEND_COOLDOWN": 0, "ANONYMOUS_RATE_LIMIT_PER_HOUR": 1000}

# One daphne process, sockets and HTTP on the same SQLite file: wait for the writer instead of failing.
DATABASES = {
    "default": {
        "ENGINE": "django.db.backends.sqlite3",
        "NAME": BASE_DIR / "shop-stand.sqlite3",
        "OPTIONS": {"timeout": 20},
    }
}

# 10.0.2.2 is the host loopback as the Android emulator reaches it (the dev environment's android base URL).
ALLOWED_HOSTS = ["127.0.0.1", "localhost", "10.0.2.2"]

# The media files beside the project's URLs (stand_urls.py).
ROOT_URLCONF = "stand_urls"

# Short-token mode (stand.sh: SHOP_STAND_ACCESS_SECONDS=5): access tokens live that many seconds, so a walk
# sees an expired access on an open screen (SessionRefreshWalkTest). Unset: the project's lifetime.
if os.environ.get("SHOP_STAND_ACCESS_SECONDS"):
    JWT_ACCESS_TOKEN_LIFETIME = int(os.environ["SHOP_STAND_ACCESS_SECONDS"])

# The web app (webApp's production build) is served from its own origin and calls this stand across origins
# with its cookie session (stapel-network's browser transport: fetch with credentials, the socket with the
# cookie): CORS with credentials for exactly those origins, and the same origins for the socket handshake.
# SHOP_WEB_ORIGINS overrides the default (scripts/web-walk.mjs serves the build on http://localhost:18793).
SHOP_WEB_ORIGINS = [o.strip() for o in os.environ.get("SHOP_WEB_ORIGINS", "http://localhost:18793").split(",") if o.strip()]
if "corsheaders" not in INSTALLED_APPS:
    INSTALLED_APPS = [*INSTALLED_APPS, "corsheaders"]
if "corsheaders.middleware.CorsMiddleware" not in MIDDLEWARE:
    MIDDLEWARE = ["corsheaders.middleware.CorsMiddleware", *MIDDLEWARE]
CORS_ALLOWED_ORIGINS = SHOP_WEB_ORIGINS
CORS_ALLOW_CREDENTIALS = True
# The client's own request headers (stapel-network: a request id on every call, the step-up verification
# token on sensitive ones) are not in django-cors-headers' defaults; without them every preflight fails.
CORS_ALLOW_HEADERS = (*default_headers, "x-request-id", "x-verification-token")
STAPEL_REALTIME = {**STAPEL_REALTIME, "ALLOWED_ORIGINS": [*STAPEL_REALTIME.get("ALLOWED_ORIGINS", []), *SHOP_WEB_ORIGINS]}
STAPEL_WS_ALLOWED_ORIGINS = [*globals().get("STAPEL_WS_ALLOWED_ORIGINS", []), *SHOP_WEB_ORIGINS]

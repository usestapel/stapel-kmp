"""Settings of the reference app's combined stand: the scaffolded project, loopback, observable media."""
import os

from config.settings import *  # noqa: F401,F403
from config.settings import BASE_DIR, STAPEL_AUTH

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

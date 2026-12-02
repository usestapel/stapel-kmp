"""Settings of the reference app's combined stand: the scaffolded project, loopback, observable media."""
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

ALLOWED_HOSTS = ["127.0.0.1", "localhost"]

# The media files beside the project's URLs (stand_urls.py).
ROOT_URLCONF = "stand_urls"

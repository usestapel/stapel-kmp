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

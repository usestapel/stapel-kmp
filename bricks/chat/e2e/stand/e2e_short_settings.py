"""The second chat instance: access tokens live 5 s and the server's heartbeat ticks every 2 s.

Each heartbeat tick re-checks the socket's JWT `exp` and closes 4401 once it passed, so an accepted
socket observably receives a 4401 close a few seconds after its token expires.
"""
from e2e_settings import *  # noqa: F401,F403
from e2e_settings import BASE_DIR, DATABASES, STAPEL_REALTIME

JWT_ACCESS_TOKEN_LIFETIME = 5
JWT_REFRESH_TOKEN_LIFETIME = 600

STAPEL_REALTIME = {**STAPEL_REALTIME, "HEARTBEAT_S": 2, "HEARTBEAT_TIMEOUT_S": 10}

DATABASES = {"default": {**DATABASES["default"], "NAME": BASE_DIR / "e2e-chat-short.sqlite3"}}

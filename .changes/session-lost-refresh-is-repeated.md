---
level: patch
modules: [stapel-session]
---
Session: a token refresh that ended without an answer is sent once more at once, with the same refresh token and for the same waiting
calls. The server may have rotated the pair: it answers the old token for 10 s and treats it as stolen afterwards, so a person used
to be signed out by the next refresh after a lost answer. Nothing is repeated once 8 s have passed since the refresh was sent.

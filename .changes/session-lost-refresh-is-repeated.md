---
level: patch
modules: [stapel-session, stapel-network]
---
Session: a token refresh that ended without an answer is sent once more at once, with the same refresh token and for the same waiting
calls. The server may have rotated the pair: it answers the old token for 10 s and treats it as stolen afterwards, so a person used
to be signed out by the next refresh after a lost answer. Nothing is repeated once 8 s have passed since the refresh began (before it connected).
In browsers and on a desktop the first loss no longer marks the device offline, which would hold the repetition for 5 s; a loss
without a repetition, or a second one, does as before. While the device is offline by another word the callers wait up to 8 s.
Not covered, so the person can still be signed out: a silent loss (noticed by the timeout, after 30 s), both answers lost, a first request
delivered after the repetition and late, a process killed before the new pair was stored, and a backend whose processes do not
share one cache (it remembers the 10 s there).

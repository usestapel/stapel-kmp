# stapel-realtime — MODULE.md

Seams, invariants and what not to do. Protocol source of truth: the backend library `stapel-realtime`
(`envelope.py`, `close_codes.py`, `consumers.py`) and the web client `@stapel/realtime`; this module mirrors
both and invents no frame, field or code.

## Seams

| Seam | What | Default |
|---|---|---|
| `RealtimeTransport` | opens one socket: `open(SocketRequest) → Opened / Rejected(status) / Failed` | `platformRealtimeTransport()` (Ktor + OkHttp / Darwin); `KtorRealtimeTransport(client)` for an app-owned `HttpClient` |
| `RequestAuthenticator` (`stapel-network`) | the bearer for the handshake, and the single-flight refresh after a 4401 | `SessionManager.authenticator`; `RequestAuthenticator.None` without sessions |
| `RealtimeConfig` | heartbeat interval/timeout, `BackoffPolicy`, degradation thresholds | backend defaults (25 s / 10 s), 1 s → 30 s backoff |
| `Clock`, `Random` | degradation timestamps, backoff jitter | injected (G-R1) |

## Credential channel (decision)

The KMP client sends the access token as the **`Authorization: Bearer <token>` handshake header** —
core's channel 1 (`stapel_core.django.jwt.channels`, tried first). Reasons: a native client can set a
header (a browser cannot, which is why the web client uses the cookie); a header is not ambient, so the
backend's origin gate (which guards the cookie only) does not apply and needs no allow-list entry for an
app; it is not in a URL, so it never lands in access logs (`?token=` is refused for that reason); and it
needs no `Sec-WebSocket-Protocol` echo from the server. The token is read fresh at every connect
(`accessToken()` refreshes proactively when it is about to expire). Cookie storage is off in the Ktor
client. Nothing in this module ever reads a token from a frame.

## Invariants (each has a test in `RealtimeClientTest` / `WireTest`)

1. Every connect opens with `hello{last_seq}` = max(own cursor, the subscriber's `lastSeq()`), read at
   connect time.
2. A journal frame (`seq` present, protocol type) at or below the cursor is dropped. A signal carrying a
   `seq` is delivered and never moves the cursor. The cursor moves after `onFrame` returns; if it
   throws, the socket is dropped and the frame is replayed on the next connect.
3. The envelope `seq` is exposed only as `RealtimeFrame.envelopeSeq` (resume cursor) and the payload's as
   `payloadSeq` (sort key); no field is called `seq`.
4. A server `ping` gets a `pong` at once. No frame for heartbeat + timeout (35 s) drops the socket and
   reconnects.
5. Close codes: 4403/4404/4410 → `Refused` (`Forbidden`/`StreamUnknown`/`Revoked`, a `kick` reason
   kept); 4401 → one refresh, immediate reconnect, a second 4401 before a `welcome` → `Refused(Session)`;
   a refresh with no verdict → backoff with the refresh still armed; anything else → backoff.
6. A refused upgrade (HTTP 401/403 — the backend closing before `accept`, which a native engine sees as a
   failed handshake with the close code lost) follows the 4401 path once, then
   `Refused(HandshakeRefused)`.
7. Backoff: full jitter over `min(base·2^(n−1), max)`, no attempt budget, reset on `welcome` (not on open).
8. `resync` is a state. The subscriber re-hydrates over REST and calls `resubscribe()`.
9. `RealtimeState.degradation` names the silence: `NeverConnected` (3 attempts or 30 s without ever
   opening), `ReconnectingLong` (60 s down after having been open, on a timer, not on an event),
   `Refused`. `refreshing` is true while a 4401 refresh is in flight and the connection is then never
   `Idle`.

## Topology

One socket per stream, the shipped v1 server's shape (`ws/chat/<uuid>`, `ws/chat/inbox`). A stream key
has at most one subscription per client (`subscribe` throws on a duplicate): the owner (a brick
repository) fans frames out itself. Multiplexing waits for a server that routes by `envelope.stream`.

## What not to do

- **No polling fallback**, not behind a flag. A refused or degraded stream is a state the UI renders.
- **Do not sort by the envelope seq** or replay by the payload seq.
- **Do not render the other person's presence from this module's state**: it describes this client's
  transport only.
- Do not put a token in the URL or a subprotocol; do not install cookie storage on the transport's client.
- Sessions: this module does not watch the session. The owner of a subscription closes it on sign-out
  (a socket left open is refused with `Session` at its next 4401 anyway).

## Not proven here

The Ktor transport (`KtorRealtimeTransport`, `platformRealtimeTransport`) compiles on every target, but
no test drives it against a real server yet: the header on the wire, close-code propagation on OkHttp
and Darwin and the refused-upgrade status parsing (`handshakeStatus`, unit-tested on message shapes only)
need an engine test with a WebSocket server (a catalog line for `ktor-server-websockets`).

# stapel-realtime — MODULE.md

Seams, invariants and what not to do. Protocol source of truth: the backend library `stapel-realtime`
(`envelope.py`, `close_codes.py`, `consumers.py`) and the web client `@stapel/realtime`; this module mirrors
both and invents no frame, field or code.

## Seams

| Seam | What | Default |
|---|---|---|
| `RealtimeTransport` | opens one socket: `open(SocketRequest) → Opened / Rejected(status) / Failed` | `platformRealtimeTransport()` (Ktor + OkHttp; `NSURLSessionWebSocketTask` on iOS; the browser's `WebSocket` in a page); `KtorRealtimeTransport(client)` for an app-owned `HttpClient` (not over Ktor's Darwin engine: it loses a refused upgrade's status; in a browser for a cookie session only: a bearer throws there) |
| `RequestAuthenticator` (`stapel-network`) | the credential for the handshake (`credential()`: a bearer, or a cookie session that sends nothing), and the single-flight refresh after a 4401 | `SessionManager.authenticator`; `RequestAuthenticator.None` only when the app declares `noSessionsModule()` (neither bound: `realtimeModule()` fails naming the fix) |
| `CredentialOrigins` (`stapel-network`) | where a socket may open: any other URL is `Refused(ForeignOrigin)` before a handshake, so neither the bearer nor a page's cookies reach it (`SocketOriginTest`) | `apiOrigins(environment)`; `realtimeModule(origins = …)` for a realtime host the environment does not name |
| `RealtimeConfig` | heartbeat interval/timeout, `BackoffPolicy`, degradation thresholds, `renewBeforeExpiry` | backend defaults (25 s / 10 s), 1 s → 30 s backoff, renew 30 s before `exp` |
| `CredentialExpiry` | when the bearer a socket was opened with expires (`RealtimeDependencies.credentialExpiry`; a bound one in `realtimeModule()`) | `CredentialExpiry.Jwt` (the unverified `exp` claim); `None` turns renewal off |
| `Clock`, `Random` | degradation timestamps, backoff jitter | injected (G-R1) |

## Credential channel (decision)

The KMP client sends the access token as the **`Authorization: Bearer <token>` handshake header** —
core's channel 1 (`stapel_core.django.jwt.channels`, tried first). Reasons: a native client can set a
header (a browser cannot, which is why the web client uses the cookie); a header is not ambient. The
backend's origin guard (`stapel_realtime.asgi.OriginGuard`) checks every handshake that carries an `Origin`
header, whatever the credential, against its allow-list (`ALLOWED_ORIGINS` plus the site registry); a
handshake without one passes. The Android, iOS and desktop transports set no `Origin` (OkHttp adds none of
its own; what `NSURLSessionWebSocketTask` adds is not measured here), so a native app needs no allow-list
entry; a page always sends its own, so a web app's origin must be listed (below). The token is not in a URL, so it never lands in access logs (`?token=` is refused for that reason); and it
needs no `Sec-WebSocket-Protocol` echo from the server. The token is read fresh at every connect
(`accessToken()` refreshes proactively when it is about to expire). Cookie storage is off in the Ktor
client. Nothing in this module ever reads a token from a frame.

`SocketRequest` is built from a `CredentialTarget` only (the URL `CredentialOrigins` admitted). A server-sent
`socket_path` is a path: `socketUrlOrNull` answers null for an absolute URL, the backend's own included. A
redirected handshake is never followed: OkHttp through Ktor and `NSURLSessionWebSocketTask` answer
`Rejected(3xx)` (`HandshakeRedirectTest`); a browser fails the socket by the WebSocket standard (not tested here).

### In a browser

`SocketRequest` carries the bearer, not headers: each transport decides the channel. The browser transport
cannot set a header; a bearer goes as the `["bearer", <token>]` subprotocol pair (channel 2). The web's
session is a cookie session (`SessionMode.HttpOnlyCookies`), which sends nothing: the browser attaches the
page's cookies for the socket's host to the handshake (channel 4, the React client's channel). Every
handshake from a page carries the page's `Origin`, so the guard applies to it whatever the channel (a bearer
subprotocol too): the backend's allow-list must name the page's origin. Measured in the browser tests
(`wasmJsTest/BrowserTransportTest`, Karma's local WebSocket server):

- the handshake carries the page's cookies and the page's `Origin`; a bearer arrives as `bearer, <token>`;
- **a server that accepts without selecting the `bearer` protocol fails the handshake in Chrome**. The backend's
  `stapel-realtime` selects it from 0.3.2 on (it echoes the scheme name, never the token); against an older one only
  the cookie channel works from a page. Not run in a browser against the real server;
- close codes and reasons reach the client (4401 → one refresh → `Live`; 4404 → `Refused(StreamUnknown)`;
  1012/1011 → backoff and reconnect), as on the other platforms (the real `RealtimeClient` over the real
  browser socket);
- a refused upgrade (HTTP 403 before `accept`) is a close 1006 before `open` to a page: `Failed`, never
  `Rejected`, so a browser never spends the handshake refresh of invariant 6 (an expired bearer: invariant 12); an expired access cookie at the handshake
  is avoided by the session's proactive refresh before `exp` (the session knows the cookie's expiry from
  the claims) and an accepted socket's 4401 takes rule 5's refresh. This is what `@stapel/realtime` does too.

### No socket without its credential (decision)

The backend reads the credential from the header, the subprotocol, the query, and the cookie last. A browser attaches the
cookies of the socket's host to every handshake, so one that goes out without the credential that was due is
authenticated as whoever owns those cookies, and the server cannot tell. The client therefore makes no such handshake, on
every platform (`mayOpenWith` in `DefaultRealtimeClient`):

| Session | Opens when | Otherwise |
|---|---|---|
| bearer | there is a token, of the account that subscribed where the bearer names one | `Refused(Session)`, no handshake, no refresh; `reconnect()` tries again |
| cookies | the account is known, and is the one that subscribed | `Refused(Session)`; a subscription made before anybody was known opens by itself as the first account named by `identityChanges`, one whose account left opens again when that account is back |
| `RequestAuthenticator.None` | always | an app without sessions: in a browser the server still sees the page's cookies |

- Why an unknown account refuses instead of relying on `expected_account`: without an account there is nothing to put in the
  parameter, and only a service that checks it would refuse. With a known one it is sent as before.
- An authenticator of your own that answers "no credential" is a session without one. An app without sessions binds `None`.
- **The standard web wiring is cookie mode**: `platformClientInfo()` says `ClientPlatform.Web` and `sessionModule()` takes
  `SessionMode.HttpOnlyCookies` in every browser. A web app is in bearer mode only when the host sets
  `SessionConfig(mode = BearerTokens)` and binds a `TokenVault` of its own (`stapel-session`).
- `KtorRealtimeTransport` puts the bearer in a header, which a page cannot send: in a browser `open` throws for a request with
  a bearer, and the stream is `Refused(Protocol)` with the reason in the log. `platformRealtimeTransport()` carries it. Any
  exception of a transport ends the stream that way: a handshake that failed is an answer (`SocketOpen.Failed`), not a throw.

## Renewal before expiry (decision)

The backend closes an accepted socket with 4401 at the first heartbeat check after the token's `exp`
and closes, without processing it, on any frame sent after `exp` (a `read` marker sent then is lost);
there is no in-band refresh and no leeway. Waiting for the cut costs a reconnect and drops what was
written in between, so an open socket is renewed ahead of it: [`CredentialExpiry`] says when its bearer
expires, and `renewBeforeExpiry` (30 s, capped at a quarter of the time the bearer had left when the socket
opened, so a 5-second token is renewed in its last ~1.2 s) before that the client calls
`RequestAuthenticator.refresh(<the socket's token>)` — the session's single-flight refresh, which rotates
only when that token is still current (compare before rotating) and otherwise answers the current one
without a network call. A different token reconnects at once and hellos with the cursor; the stream stays
`Live` and the aggregate `Open` through the swap (`StreamStatus` does not flash `Replaying` for the
catch-up). No verdict, or the same token, keeps the socket: the server's 4401 then takes the reactive path.

Why a realtime-side seam and not a session call: `stapel-realtime` and `stapel-session` share rank 4
(`gradle/substrate-ranks.properties`), so neither may depend on the other; `RequestAuthenticator`
(stapel-network, rank 3) already carries both the bearer and the single-flight refresh, and the only
missing fact — when the bearer expires — is a property of the bearer itself. `CredentialExpiry.Jwt` reads
its `exp` the way `stapel-session`'s `jwtExpiry` does (no signature check: the client only schedules with
it); an app with opaque tokens binds its own `CredentialExpiry`, or gets the reactive path alone.

The socket is read by its own coroutine into a channel: the renewal and silence timers wait on the
channel, never on a platform `receive()` (cancelling `NSURLSessionWebSocketTask`'s pending receive drops
the message it was about to deliver).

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
5. Close codes: 4400/4403/4404/4410 → `Refused` (`Protocol`/`Forbidden`/`StreamUnknown`/`Revoked`, a `kick` reason
   kept; 4400 is a defect of this client, an unreadable account id included: report it); 4401 → one refresh, immediate reconnect, a second 4401 before a `welcome` → `Refused(Session)`;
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
10. Renewal: an open socket whose bearer has a known expiry asks for a refresh `renewBeforeExpiry` (≤ ¼ of
   the time left) before it; a new credential reconnects at once, stays `Live`, resumes from the cursor;
   no verdict or the same credential keeps the socket (`aSocketIsRenewedBefore…`,
   `aRenewalWithoutAVerdict…`, `noRenewalWithoutAKnownExpiry…`).
11. No handshake without the credential that is due (`aBearerSessionWithoutAToken…`, `aBearerSessionThatEnded…`,
   `aCookieSocketWaits…`), nor with another account's (`aBearerSubscriptionIsNotOpened…`, `aCookieStreamRefused…`; in the
   browser, by the arguments of `new WebSocket`, `BrowserTransportTest`).
12. A failed handshake whose bearer is within `renewBeforeExpiry` of its expiry, or past it, asks for a refresh after the
   backoff and before the next attempt, on every platform. Without a verdict an expired bearer is not offered again: the next
   backoff asks again. In a browser a bearer refused for another reason (revoked, no readable `exp`) is only retried
   (`anExpiredBearerIsRefreshed…`, `withoutAVerdictTheRefresh…`).

## Topology

One socket per stream, the shipped v1 server's shape (`ws/chat/<uuid>`, `ws/chat/inbox`). A stream key
has at most one subscription per client (`subscribe` throws on a duplicate): the owner (a brick
repository) fans frames out itself. Multiplexing waits for a server that routes by `envelope.stream`.

## What not to do

- **No polling fallback**, not behind a flag. A refused or degraded stream is a state the UI renders.
- **Do not sort by the envelope seq** or replay by the payload seq.
- **Do not render the other person's presence from this module's state**: it describes this client's
  transport only.
- Do not put a token in the URL; the subprotocol is the browser transport's channel and nobody else's. Do not install cookie
  storage on the transport's client.
- Accounts: under a cookie session a subscription is the account's that asked for it; it is not opened with another
  account's cookies (`Refused(Session)`). An open socket is closed at once when the session becomes
  another account's or nobody's (`RequestAuthenticator.identityChanges`, or a `caller()` that named somebody and no longer
  does), and one whose handshake was under way is closed before its `hello`; the owner subscribes anew as the new account.
  A handshake names the session's account in the query when the stream's service (the first segment of its key) is told the
  account with its writes, by the same `ExpectedAccountServices` (`RealtimeDependencies.expectedAccount`), never on its own
  (`RealtimeConfig.expectedAccountParameter`, `?expected_account=`; a browser cannot add a header to one). A server that
  refuses it does so before the upgrade (HTTP 403, which a browser does not tell from any failed connection), or closes with
  4409. So under a cookie session **every failed open and a 4409 first ask the session whose it is**
  (`RequestAuthenticator.recheckIdentity`, one question at a time for all streams): the same account reconnects with the
  normal backoff, after a 4409 once: a second one within a minute (of the clock, sleep included) and before a `welcome` asks nobody and stays `Refused(Session)` until `reconnect()`
  or a change of the session; another one or nobody is `Refused(Session)` and never opened again as the former one, and while there is
  no answer nothing is opened. 4409 (sent by servers that accept first) refuses the stream before the answer; only "the
  same account" brings it back. A cookie session therefore never says `HandshakeRefused`. A bearer session asks nobody: 4409
  is `Refused(Session)`, the rest is as without accounts. A server that ignores the parameter opens the socket as whoever
  the cookies are of.
- Sessions: a bearer session that ends, or becomes another account's, closes its open sockets at once too
  (`identityChanges`). A stream is never opened again with another account's token
  (`Refused(Session)`; the account is the bearer's `accountId`, a bearer without one is not compared).

## What the backend does not enforce mid-socket (not worked around here)

Logout, a revoked refresh token or a ban before `exp` is enforced only at the handshake: an accepted
socket lives on until its token's `exp` (at most one access-token lifetime, plus up to one heartbeat-check
spacing — `max(HEARTBEAT_S, HEARTBEAT_TIMEOUT_S)`, 25 s with the defaults). The client does not try to
compensate (it cannot see a ban); the owner of a subscription closes it on sign-out, and renewal then
fails with `SessionEnded`, so the next 4401 ends the stream `Refused(Session)`. Delegated (read-only)
tokens are refused on sockets.

## Proven against a live server (`bricks/chat/e2e`, daphne)

Re-proven on stapel-chat 0.15.1 / stapel-realtime 0.2.4 / stapel-core 0.100.x (first proven on 0.13.0 /
0.2.3).

On OkHttp (JVM) and on `NSURLSessionWebSocketTask` (iOS simulator): the bearer header is accepted; a
missing, garbage, expired or non-participant credential and an unknown stream are all refused before
`accept` as **HTTP 403** (the 4401/4403/4404 distinction never reaches a native client); the client then
spends one refresh and ends `Session` (no session) or `HandshakeRefused`, or goes `Live` when the refresh
gave a good token; a `kick` followed by close **4410** arrives on both engines and ends `Revoked` with the
kick's reason; `hello{last_seq}` replays exactly the missed revisions once; a gap wider than the window
answers `resync`. iOS uses `NSURLSessionWebSocketTask` directly: Ktor's Darwin engine reports a refused
upgrade as a bare `NSURLErrorBadServerResponse` (`Failed`), and an expired token would then be retried
with backoff forever instead of refreshed (`DarwinHandshakeTest`).

Token expiry on an accepted socket (stapel-chat 0.15.1, the short instance: 5-second token, heartbeat 2 s /
pong window 10 s): the server closes 4401 at its first check after `exp` — measured 8.0 s after `exp` on a
listening socket, consistent with checks spaced alternately `HEARTBEAT_S` and `HEARTBEAT_TIMEOUT_S` apart
(stapel-realtime 0.2.4's loop sleeps the full pong window before re-checking), so the worst case is
`max(HEARTBEAT_S, HEARTBEAT_TIMEOUT_S)`; a `send` frame after `exp` closes 4401 and is not stored; the
expired token's reconnect is refused (HTTP 403). With renewal off the client refreshes once, reconnects
with `hello{last seen seq}` and is `Live` again with the message sent meanwhile exactly once
(`aCutExpiredSocketRefreshes…`); with renewal on, one thread outlived four 5-second tokens with no server
close and the stream never left `Live` (`withRenewalAnOpenThreadOutlives…`). Engine facts per platform are
in `bricks/chat/e2e/README.md`.

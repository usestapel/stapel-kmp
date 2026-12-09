# stapel-chat-e2e

The chat domain (`stapel-chat`) and the realtime transport (`stapel-realtime`) against a REAL backend, on
the JVM (Ktor over OkHttp), on the iOS simulator (`NSURLSessionWebSocketTask`) and in a headless Chrome
(Kotlin/Wasm, the web's cookie session). No mocked server.
Never published.

```sh
bricks/chat/e2e/stand/stand.sh up        # stapel-tools 0.89.1 from PyPI, --type minimal --modules auth chat,
                                         # prototype posture; stapel-chat 0.15.2 / stapel-realtime 0.2.4 /
                                         # stapel-core 0.100.0 (chat's floors) / stapel-auth 0.54.1 (the
                                         # pinned auth contract; it admits core 0.100), served by daphne
./gradlew :stapel-chat-e2e:jvmTest :stapel-chat-e2e:iosSimulatorArm64Test :stapel-chat-e2e:wasmJsBrowserTest \
    -Pstapel.e2e.baseUrl=http://127.0.0.1:18781/ \
    -Pstapel.e2e.shortBaseUrl=http://127.0.0.1:18782/
bricks/chat/e2e/stand/stand.sh down      # stops only what the script started (pid files)
bricks/chat/e2e/stand/stand.sh purge     # down + delete build/stand
```

The stand is scaffolded into `build/stand/` with its own Python 3.12 venvs and runs natively: SQLite,
`daphne` (the ASGI server the scaffold adds for the socket routes; the backend's `manage.py check`, run
before each start, refuses a deployment that cannot serve them) and the in-memory channel layer the
minimal scaffold configures (one process per instance, so no redis and no Docker). Both instances bind
127.0.0.1 only:

| Instance | Port | Settings overlay |
|---|---|---|
| main | 18781 (`CHAT_STAND_PORT`) | `e2e_settings.py`: replay window `MAX_REPLAY` 5, short OTP cooldown |
| short | 18782 (`CHAT_SHORT_PORT`) | `e2e_short_settings.py`: the same plus a 5-second access token and a 2-second server heartbeat (pong window 10 s) |

The Gradle module is plain Kotlin multiplatform (jvm + iosSimulatorArm64; the `stapel.brick-e2e` family
is JVM-only). The base URLs reach both targets as a generated constant. Without `-Pstapel.e2e.baseUrl`
the test tasks are skipped, so `check` stays hermetic; without `-Pstapel.e2e.shortBaseUrl` the four
expiry scenarios print `SKIPPED` and pass. A device renews its sockets before the token's `exp` (the
default, `CredentialExpiry.Jwt`) unless built with `renewal = false`.

## In the browser (`wasmJsBrowserTest`, `WebSessionTest`)

The page is served by Karma on the fixed origin `http://localhost:18790` (`karma.config.d/e2e.js`) and calls
the stand as `http://localhost:<port>`: the same site, so the httpOnly `SameSite=Lax` cookies travel. The
stand admits that origin in `e2e_settings.py`: CORS with credentials (the minimal preset ships no CORS
middleware; the overlay adds django-cors-headers), stapel-realtime's ASGI origin guard
(`STAPEL_REALTIME["ALLOWED_ORIGINS"]`, which refuses any handshake whose `Origin` is not listed) and core's
cookie-credential origin gate (`STAPEL_WS_ALLOWED_ORIGINS`). `$CHROME_BIN` names the browser.

One page is one cookie jar, so the multi-device suites below do not run in the browser (the task's filter
runs `WebSessionTest` only); the second party is a bearer session in the same page that only calls REST.

| Test | What the live server proves |
|---|---|
| `aCookieSessionSignsInChatsLiveAndSignsOut` | e-mail code sign-in in `SessionMode.HttpOnlyCookies`: no token kept, the page sees only `stapel_auth_hint`; the thread's socket opens on the cookie (no subprotocol) from the page's origin; the peer's message arrives as a `live` frame; a send from the page is read by the peer; a cold start finds the session through the hint (one refresh probe, `Authenticated` with the account id); logout clears the cookies and a new start is signed out |
| `anExpiredCookieIsRefreshedForCallsAndTheCutSocket` | short instance: after the 5-second access cookie expires the session refreshes through the bodiless `POST /token/refresh/` (the refresh cookie), the server cuts the socket with 4401, the client spends one refresh and is `Live` again, and a message sent after expiry arrives |

## Scenarios (JVM and iOS)

| Test | What the live server proves |
|---|---|
| `bearerHeaderHandshakeIsAccepted` | `Authorization: Bearer` on the handshake → `welcome{server_seq}` on the conversation's stream, `replay_done` |
| `handshakeWithoutAValidCredentialIsRefusedBeforeAccept` | no token, a garbage token, a non-participant's valid token, an unknown conversation: each answered **HTTP 403** before `accept` (the close code is never seen) |
| `realtimeClientClassifiesRefusedHandshakes` | no credential → one refresh → `Refused(Session)`; garbage → one refresh → `Refused(HandshakeRefused)`; non-participant → two 403 handshakes → `Refused(HandshakeRefused)` |
| `leavingTheConversationKicksTheOpenSocketWith4410` | leaving (`DELETE …/conversations/{id}`) sends `kick{reason: left_conversation}` and close **4410** → `Refused(Revoked)` with that reason; the client does not reconnect (a deliberate new handshake is accepted: leaving hides, the participant row stays) |
| `anExpiredTokenAtTheHandshakeCostsOneRefreshAndTheStreamGoesLive` | short instance: an expired bearer → 403 → one real session refresh → reconnect → `Live` |
| `anAcceptedSocketIsClosed4401AfterItsTokenExpires` | short instance, raw engine: a listening socket is closed **4401** at the server's first check after `exp` (delay measured, < 11 s: the checks are `HEARTBEAT_S` and `HEARTBEAT_TIMEOUT_S` apart in turn); the expired token's reconnect is HTTP 403; a `send` frame written after `exp` closes 4401 and is not stored |
| `aCutExpiredSocketRefreshesReconnectsAndLosesNoMessage` | short instance, renewal off: the thread's socket is cut 4401 → one refresh through the session → reconnect with `hello{last seen seq}` → `Live`; a message the other person sent while it was cut arrives exactly once |
| `withRenewalAnOpenThreadOutlivesSeveralTokensWithoutA4401` | short instance, renewal on: one open thread for four 5-second token lifetimes with a message every 2.5 s — no 4401 from the server, ≥ 4 renewals, the stream never leaves `Live`, every message exactly once |
| `wireShapesDecodeAsDeclared` | the `live` payload has exactly the keys of the generated `MessagePayload` (from the pinned `wire.json`) and decodes strictly; the envelope `seq` is the row's `rev_seq` (red while the stand serves a newer chat than `contracts/chat` pins: it names the keys the pin lacks) |
| `aRefusedSocketSendEchoesItsClientMsgId` | a `send` frame with an empty body → `error{code: empty, client_msg_id}` echoing the send's id (null, key present, when the send carried none); the socket stays open |
| `aSentMessageArrivesLiveInTheOtherThread` | `ChatThread.send` on one device → a `live` frame and the message in the other device's open thread; the sender's outbox empties |
| `editAndDeleteArriveAsRevisionsAndTheTombstonePurges` | edit keeps `seq`, raises `rev_seq`, `edited`; delete purges on both sides; three live revisions, each once |
| `aReconnectReplaysExactlyTheMissedRevisionsOnce` | thread closed, two sends + one edit from the other side, reopened from the cache: `hello{cursor}` replays exactly cursor+1…tip, in order, once |
| `aCursorOlderThanTheWindowResyncsAndTheThreadRecovers` | a gap of 7 > window 5 → `resync{gap, window, server_seq}` → REST re-hydration → `Live` with every message, and live again afterwards |
| `markersAndTypingArrive` | `markDelivered` / `markRead` over the socket move the other side's participant markers; `setActivity("typing")` shows there (never to the viewer) |
| `olderHistoryPagesPastOnePage` | page size 3, eight messages: `direction=next` + `next_anchor` pages older history to `m1`, `hasOlder` false at the end |
| `theInboxStreamNudgesTheConversationList` | the inbox stream's `chat.inbox` moves the row with the new last line and one more unread |
| `aHiddenMessageIsAPlaceholderForReadersAndAnUnhideRestoresItAsANewRevision` | a scope room; `POST …/hide` → the reader's `live` frame is the hidden shape (`hidden: true`, empty body, not deleted) under a newer `rev_seq`, the thread holds a placeholder at the same `seq`; `POST …/unhide` → the body is back under a still newer `rev_seq` |
| `aMovedMessageLeavesItsRoomForGoodAndItsCopyNamesTheOriginal` | `POST …/move` → the original's frame is a tombstone with `moved_to`, the reader purges it (a later page does not bring it back); the copy carries `moved_from` |
| `aClosedRoomIsReadOnlyLiveAndASendIntoItFailsOnceWithItsCode` | `PATCH …{state: closed}` → `chat.room.updated` makes the open thread `RoomClosed` and leaves a `chat.room.closed:…` system line; a send is refused `error.403.chat_room_closed`, failed once, not retried, not stored; reopening gives `Writable` back |
| `aKickEndsTheOpenThreadAndLetsItsStreamGo` | leaving → the open `ChatThread` is `Ended(LeftConversation)` with its history, the stream `Closed`; a new handle subscribes again |

The stand is standalone (no mandate seam), so the shipped `DefaultScopeProvider` admits every signed-in
account to room management and moderation: the moderation scenarios run with ordinary test accounts.
`access_revoked` is not triggered here: it needs a subject type with a host access policy and the host's
`chat.refresh_room_access` call; the client side of it is covered by the domain's `ModerationTest`.

## Token expiry, measured (stapel-chat 0.15.1, short instance)

| | OkHttp (JVM) | `NSURLSessionWebSocketTask` (iOS simulator) |
|---|---|---|
| close a listening socket receives after `exp` | `4401`, reason none | `4401` (`closeCode`), reason none |
| delay after `exp` | 8.0 s | 7.9 s |
| reconnect with the expired token | HTTP 403 | HTTP 403 |
| `send` frame written after `exp` | closed 4401, not stored | closed 4401, not stored |
| renewal off: cut → `Live` again | 0.40 s, 1 refresh, `hello{1}` | 0.08 s, 1 refresh, `hello{1}` |
| renewal on, 21 s of 5-second tokens | 7 sockets, 6 refreshes, no server close, always `Live` | the same |

## What the real server did that the contract does not say (lines for the backend train)

1. **4401 on an accepted socket, at a heartbeat check.** Up to stapel-chat 0.14.1 / core 0.99.8 the
   server never closed an accepted socket past `exp` (the validated claims carried no `exp`). From
   stapel-chat 0.15.1 / stapel-realtime 0.2.4 / core 0.100.0 it does, at the first check of its heartbeat
   loop after `exp`; the loop sleeps `HEARTBEAT_S`, checks, pings, sleeps the whole pong window
   `HEARTBEAT_TIMEOUT_S`, checks, so the delay after `exp` is up to `max(HEARTBEAT_S,
   HEARTBEAT_TIMEOUT_S)` (25 s with the defaults 25 / 10; 10 s on the short instance), not one heartbeat.
   Logout or a ban before `exp` is not enforced mid-socket (it lives until `exp`).
2. **Every refusal before `accept` is HTTP 403 on the wire** (daphne): 4401 / 4403 / 4404 cannot be told
   apart by a native client, so "refused" vs "stale credential" is decided by spending one refresh.
3. **`seq` is not gapless per message**: it is allocated from the same counter as `rev_seq`, so after a
   send, an edit and a delete the next message gets `seq` 4 (the backend MODULE.md says "gapless").
   The client never assumed contiguity.

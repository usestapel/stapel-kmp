# stapel-chat-e2e

The chat domain (`stapel-chat`) and the realtime transport (`stapel-realtime`) against a REAL backend, on
the JVM (Ktor over OkHttp) and on the iOS simulator (`NSURLSessionWebSocketTask`). No mocked server.
Never published.

```sh
bricks/chat/e2e/stand/stand.sh up        # stapel-tools 0.89.1 from PyPI, --type minimal --modules auth chat,
                                         # prototype posture; stapel-chat 0.14.1 / stapel-auth 0.54.1 /
                                         # stapel-core 0.99.8 / stapel-realtime 0.2.3 (the pinned
                                         # contracts), served by daphne
./gradlew :stapel-chat-e2e:jvmTest :stapel-chat-e2e:iosSimulatorArm64Test \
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
| short | 18782 (`CHAT_SHORT_PORT`) | `e2e_short_settings.py`: the same plus a 5-second access token and a 2-second server heartbeat |

The Gradle module is plain Kotlin multiplatform (jvm + iosSimulatorArm64; the `stapel.brick-e2e` family
is JVM-only). The base URLs reach both targets as a generated constant. Without `-Pstapel.e2e.baseUrl`
the test tasks are skipped, so `check` stays hermetic; without `-Pstapel.e2e.shortBaseUrl` the two
expiry scenarios print `SKIPPED` and pass.

## Scenarios (both engines)

| Test | What the live server proves |
|---|---|
| `bearerHeaderHandshakeIsAccepted` | `Authorization: Bearer` on the handshake → `welcome{server_seq}` on the conversation's stream, `replay_done` |
| `handshakeWithoutAValidCredentialIsRefusedBeforeAccept` | no token, a garbage token, a non-participant's valid token, an unknown conversation: each answered **HTTP 403** before `accept` (the close code is never seen) |
| `realtimeClientClassifiesRefusedHandshakes` | no credential → one refresh → `Refused(Session)`; garbage → one refresh → `Refused(HandshakeRefused)`; non-participant → two 403 handshakes → `Refused(HandshakeRefused)` |
| `leavingTheConversationKicksTheOpenSocketWith4410` | leaving (`DELETE …/conversations/{id}`) sends `kick{reason: left_conversation}` and close **4410** → `Refused(Revoked)` with that reason; the client does not reconnect (a deliberate new handshake is accepted: leaving hides, the participant row stays) |
| `anExpiredTokenAtTheHandshakeCostsOneRefreshAndTheStreamGoesLive` | short instance: an expired bearer → 403 → one real session refresh → reconnect → `Live` |
| `serverDoesNotYetCloseAnAcceptedSocketWhoseTokenExpired` | short instance: pins today's backend behaviour (no 4401 on an accepted socket past `exp`, see below) |
| `wireShapesDecodeAsDeclared` | the `live` payload has exactly the keys of the generated `MessagePayload` (from the pinned `wire.json`) and decodes strictly; the envelope `seq` is the row's `rev_seq` |
| `aRefusedSocketSendEchoesItsClientMsgId` | a `send` frame with an empty body → `error{code: empty, client_msg_id}` echoing the send's id (null, key present, when the send carried none); the socket stays open |
| `aSentMessageArrivesLiveInTheOtherThread` | `ChatThread.send` on one device → a `live` frame and the message in the other device's open thread; the sender's outbox empties |
| `editAndDeleteArriveAsRevisionsAndTheTombstonePurges` | edit keeps `seq`, raises `rev_seq`, `edited`; delete purges on both sides; three live revisions, each once |
| `aReconnectReplaysExactlyTheMissedRevisionsOnce` | thread closed, two sends + one edit from the other side, reopened from the cache: `hello{cursor}` replays exactly cursor+1…tip, in order, once |
| `aCursorOlderThanTheWindowResyncsAndTheThreadRecovers` | a gap of 7 > window 5 → `resync{gap, window, server_seq}` → REST re-hydration → `Live` with every message, and live again afterwards |
| `markersAndTypingArrive` | `markDelivered` / `markRead` over the socket move the other side's participant markers; `setActivity("typing")` shows there (never to the viewer) |
| `olderHistoryPagesPastOnePage` | page size 3, eight messages: `direction=next` + `next_anchor` pages older history to `m1`, `hasOlder` false at the end |
| `theInboxStreamNudgesTheConversationList` | the inbox stream's `chat.inbox` moves the row with the new last line and one more unread |

## What the real server did that the contract does not say (lines for the backend train)

1. **No 4401 on an accepted socket.** stapel-realtime 0.2.3's heartbeat closes 4401 when
   `scope["stapel_claims"]["exp"]` has passed, but stapel-core's `jwt_provider.validate_token`
   returns the user claims without `exp`/`iat`, so the check never fires: a socket outlives its access
   token for as long as it stays up (observed on core 0.99.5 and again on 0.99.8 with stapel-chat
   0.14.1: pings past a 5-second token, no close in 20 s). `wire.json` 0.14.1 documents 4401 as "the token
   expired on an open socket", which the stand does not do.
2. **Every refusal before `accept` is HTTP 403 on the wire** (daphne): 4401 / 4403 / 4404 cannot be told
   apart by a native client, so "refused" vs "stale credential" is decided by spending one refresh.
3. **`seq` is not gapless per message**: it is allocated from the same counter as `rev_seq`, so after a
   send, an edit and a delete the next message gets `seq` 4 (the backend MODULE.md says "gapless").
   The client never assumed contiguity.

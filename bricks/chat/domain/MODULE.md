# stapel-chat — MODULE.md

The KMP client of the backend `stapel-chat` (pinned 0.13.0). Read the backend's `MODULE.md` for the
protocol; this file says how the client half keeps it.

## Layout

| Package | What | Who writes it |
|---|---|---|
| `stapel.chat.api` (+ `.model`, `.error`) | `ChatApi`, models, per-operation errors, from `contracts/chat/` | stapel-codegen (never by hand; `stapelGenerateCheck`) |
| `stapel.chat` | `StapelChat` (entry), `ChatInbox` (list + inbox stream), the outbox | hand-written |
| `stapel.chat.thread` | `ChatThread` (one conversation), `ThreadSnapshot` (the rules), `ThreadState` | hand-written |
| `stapel.chat.model` | `ChatMessage` (REST and socket shapes in one type), `OutboxEntry`, `Activity` | hand-written |
| `stapel.chat.presentation` | `ConversationListPresenter`, `ThreadPresenter` | hand-written |
| `stapel.chat.di` | `chatModule()` | hand-written |

## Seams

- `ChatDependencies`: `ChatApi`, the app's `StapelCache` (threads, the inbox page and the outbox are
  entries in it: durable with `cacheRoomModule()`, wiped with the account), the app's `RealtimeClient`,
  the app scope, `Clock`, `IdGenerator` (`client_msg_id`).
- `ChatConfig`: the HTTP base URL socket URLs are built beside, the viewer id, page size, the inbox route.

## Invariants (each has a test)

1. **Two sequences.** Messages are upserted by id and ordered by the payload `seq`; the envelope `seq`
   (`rev_seq`) is only the resume cursor (`ThreadSnapshotTest`).
2. An older revision never overwrites a newer one; a tombstone purges its id and the id stays purged
   (`ThreadSnapshot.purged`), so a late REST page cannot resurrect it.
3. **Hydration** reads the conversation (`last_seq`) BEFORE the newest history page and makes that
   `last_seq` the cursor, so everything newer is replayed (`ThreadTest`). A cached thread opens from the
   cache at once and resumes from its stored cursor without a history call.
4. **Resync** replaces the held messages with a fresh REST page and hellos with the conversation's
   `last_seq`: an old message edited inside the gap cannot survive with a stale body. Older history is
   paged from REST (`direction=next` with `next_anchor`: the backend orders by `-seq`).
5. **Sends** go over REST `POST …/messages` with a fresh `client_msg_id` (idempotent on the server). The
   entry is in the durable outbox before the request; it leaves when the committed row with that id
   arrives by REST or by the socket echo. No response / 5xx / 429 keeps it waiting (retried after the
   next `welcome` or `ChatThread.flush()`), in order; a 4xx marks that entry failed (its error code) and
   later entries still go.
6. **Markers** move forward only; over the socket (`read`/`delivered`) when it is open, REST otherwise.
7. **Activity**: others' states are shown until their `ttl_s` lapses (no "stopped" event); the viewer's
   own are ignored; the viewer's same state is re-sent no faster than its ttl.
8. **Presence** comes from `participants[].online/last_seen_at` and `chat.presence.changed` — the other
   person's sockets, never this client's transport state.
9. **Inbox**: a `chat.inbox` signal for a row on the page moves it to the top with the drawn last line and
   one more unread when someone else wrote it (system lines never raise a badge); an edit, a tombstone,
   an unknown row or a cleared history refetches; every (re)`welcome` refetches.

## Contract notes

- The socket payloads (`message_id` instead of REST's `id`; the `chat.*` signals) are not in the pinned
  OpenAPI contract. They are declared by hand in `internal/Wire.kt` from the backend's documented wire
  shapes and pinned by tests; the right fix is a wire schema published by the backend and pinned here.
- The pinned schema has no named examples (`ChatContractExamples.all` is empty).

## Composer state (`ThreadPresenter`)

The composer, the reply target and the edit in progress are presenter state, never server state.
`ReplyTo(id)` makes the next `Send` carry `reply_to`; `StartEdit(id)` (own messages only) puts the message's
body in the composer, keeps the draft and gives it back on cancel or after the save; `Send` while editing
PATCHes the message and never posts a new one (`PresenterTest`).

## What not to do

- No polling fallback, no "refresh every few seconds" when the socket is down: render
  `StapelChat.realtimeState` / `ThreadState.stream`.
- Never sort by the envelope seq or by time; never treat a signal as durable.
- No drafts on the server: the composer is presenter state.
- Do not render presence from `realtimeState`.

## Not done yet

Support queue / assign / resolve, leave / rejoin / clear and creating conversations are in the generated
API but have no repository or presenter. The inbox holds the first page only (no paging). Attachments
are sent as given (`List<JsonElement>`); uploading them is the app's (stapel-cdn) job.

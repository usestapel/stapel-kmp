# stapel-chat — MODULE.md

The KMP client of the backend `stapel-chat` (pinned 0.19.1: REST schema and socket `wire.json`). Read the backend's `MODULE.md` for the
protocol; this file says how the client half keeps it.

## Layout

| Package | What | Who writes it |
|---|---|---|
| `stapel.chat.api` (+ `.model`, `.error`) | `ChatApi`, models, per-operation errors, from `contracts/chat/` | stapel-codegen (never by hand; `stapelGenerateCheck`) |
| `stapel.chat.api.wire` | socket payloads (`MessagePayload`, `ChatReadPayload`, `ErrorSendPayload`, …) and `ChatWire` (frame types, error codes, close codes, kick reasons, socket routes and stream keys), from `contracts/chat/wire.json` | stapel-codegen (never by hand; `stapelGenerateCheck`) |
| `stapel.chat` | `StapelChat` (entry), `ChatInbox` (list + inbox stream), the outbox | hand-written |
| `stapel.chat.thread` | `ChatThread` (one conversation), `ThreadSnapshot` (the rules), `ThreadState` | hand-written |
| `stapel.chat.model` | `ChatMessage` (REST and socket shapes in one type), `OutboxEntry`, `Activity` | hand-written |
| `stapel.chat.presentation` | `ConversationListPresenter`, `ThreadPresenter`, `PeoplePickerPresenter`, `DirectOpenPresenter` | hand-written |
| `stapel.chat.people` | `ChatPeopleDirectory` (where the people picker finds people), `ChatContact`, `ChatPeopleAnswer` | hand-written |
| `stapel.chat.upload` | `ChatUploads` (the composer's upload queue seam), `ChatUploadsFactory`, `MediaUploaderQueue`, `StagedPicture`, `StagePhase`, `PictureToSend`, `LocalPicture` | hand-written |
| `stapel.chat.di` | `chatModule()` | hand-written |

## Seams

- `ChatDependencies`: `ChatApi`, the app's `StapelCache` (threads, the inbox page and the outbox are
  entries in it: durable with `cacheRoomModule()` or, on the web, `cacheIndexedDbModule()`, wiped with the account), the app's `RealtimeClient`,
  the app scope, `Clock`, `IdGenerator` (`client_msg_id`).
- `ChatConfig`: the HTTP base URL socket URLs are built beside, the viewer id, page size, the inbox route, and the two
  switches `sendPictures` / `sendVoice` (`chatModule(sendPictures = …, sendVoice = …)`, on by default). Off, the thread
  presenter offers nothing and refuses the intents whatever is bound and whatever the server takes; received pictures
  and voice are in the thread as before, and what already waits in the outbox still goes (`UploadsTest`, `VoiceTest`).
  They bound the composer: an app's own `ChatThread.send` / `sendVoice` call is the app's decision.
  `attachmentRetryLimit` (3 minutes; `chatModule(attachmentRetryLimit = …)`) ends the retries of a send whose attachment
  the server cannot check (invariant 5); `Duration.INFINITE` = never.
- **A file that is gone:** `AttachmentResponse.isFileGone` (`meta_reason` `unknown_ref`); `isUnavailable` is either case.
- **An attachment without a link:** `AttachmentResponse.isLinkWithheld` is true when the server names a file but may not
  give its link (`meta_reason` `not_authorized`): show its name, load nothing. The link may come with a later update.
- **First load failed:** `ThreadState.conversation` is the row the conversation list holds (null without one) while
  `shown` stays false; the thread's own row replaces it (`ConsumerDefectsTest`).
- **Pictures** (`ChatUploads`): the chat never depends on the media brick. `chatModule()` hands the thread
  presenter a bound `ChatUploadsFactory` if there is one, else `ChatUploadsFactory.over` (a `MediaUploaderQueue`) a bound
  `stapel.wire.MediaUploader` (stapel-cdn's `cdnModule()` binds `CdnUploader`: prepare with the app's
  codec, dedup, upload, settle), else nothing (`ThreadViewState.canAttach` false). `MediaUploaderQueue`
  runs one `upload(MediaPurpose.Image, …)` per picture, three at once, progress forwarded; a retry runs
  the call again (the store's dedup makes bytes it holds cost nothing). An app that wants stapel-cdn's
  checkpointed `UploadQueue` (a retry resumes from its last finished step) binds a `ChatUploadsFactory`
  adapting it; `UploadPhase` maps to `StagePhase` (Queued/Preparing/Hashing/Checking/Settling → Preparing,
  Uploading → Uploading, Done → Done(ref), Failed → Failed(error, retryable), Cancelled → Failed retryable).

- **People** (`ChatPeopleDirectory`): neither the chat nor the profiles service lists or searches people, so
  the app supplies the lookup: `find(query, cursor)` answers a `Page` with the next cursor, `NoPermission` or
  `Failed`. An empty query asks whom to show before anything is typed; a new query cancels the running call.
  `StapelChat.openDirect(userId)` needs no directory.
- `ChatDependencies.lifecycle`: the app's foreground state, for `viewing` (invariant 13); null = always in front.

## Direct conversations (each has a test)

- **Opening** (`StapelChat.openDirect`, `OpenDirectTest`): a thread the inbox already holds is answered at once;
  otherwise the server's get-or-create runs, one request per person however many callers wait, and repeated or
  racing calls end in the same conversation. `error.403.chat_send_refused` covers a block either way, the
  app's rules and an unknown id without saying which (`isDirectRefusal`): never show a guess.
- **`viewing`** (`ChatThread.setViewing`, `ThreadIntent.OnScreen`, `ViewingTest`): while a handle says its direct
  thread is on screen, the app is in front and the stream is up, the frame `viewing {active: true}` goes out at
  once and every 4 s; `active: false` goes out when any of the three ends, and before the socket is closed. A
  server with `viewing_lease_s` 0 gets none, and a change of it is followed while the thread is shown.
- **Drafts** (`DirectThreadTest`): the composer's text and quote are kept per conversation in memory for the
  signed-in account, beyond the life of a presenter. Pictures staged and not sent are dropped with their
  presenter, their uploads stopped: coming back finds the text without them. A presenter belongs to the
  account it was created for: once another one signs in it writes no draft and sends nothing. It writes a draft
  only when it changed it, so a second screen of the same conversation erases nothing. An edit stays in the composer
  until the server took it, so a refused one can be corrected or sent again.
- **Capabilities** (`StapelChat.capabilities`): `chat_kinds` without `direct` offers no new direct conversation,
  `attachments` false offers no pictures and no voice, and no more than `max_attachments` pictures are staged
  (`ThreadViewState.attachmentRoom`). Until the answer is known (loading, failed) nothing that needs it is
  offered; a failed read is tried again every 30 s (`UploadsTest`, `VoiceTest`). A text over `max_body_length` (code points of the
  trimmed text) is not sent (`ThreadViewState.canSend`); one already queued that the server refuses stays with its
  reason. `edit_window_s` is left to the server: a refused edit keeps its text and shows the error's text. The edit window is not timed here because the client has no server clock to time it by.
- **A linked message** (`ChatThread.find`, `ThreadIntent.ShowMessage`, `LinkedMessageTest`): looked for among the
  held messages, then in the socket's first replay, then by its own `seq` (`GET …/messages/<id>`): the newest
  page, or the older pages up to it, at most 1000 messages back. `focus` stays until it is shown or known not to
  be reachable.
- **Leaving the picker** (`PeoplePickerIntent.Leave`): the pick is given up; its late answer opens nothing.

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
   arrives by REST or by the socket echo. No response / timeout / 408 / 5xx / 429 makes it wait and be
   retried (below), in order; any other 4xx marks that entry failed (its error code) and later entries
   still go. A socket `error` frame carrying an outbox entry's `client_msg_id` marks that
   entry failed with the socket code, except `unavailable` (the backend's retryable refusal), which makes
   it wait like a 5xx; an error without `client_msg_id`, or for an id not in the outbox, changes nothing
   (`ThreadTest.aSocketErrorCarryingAClientMsgIdMarksThatEntryFailed`). A discarded entry is never sent,
   whether it was waiting, uploading its recording (the upload is stopped, a late result dropped) or uploaded
   and not posted; only a post already on its way cannot be called back (`VoiceTest`, `UploadsTest`,
   `DirectThreadTest`). `SendRefusal.catalogCode` is the catalog code of a refusal's text for REST and socket
   codes alike.
   The outbox is read from the cache every time, so it is the signed-in account's partition: a thread
   opened before the session names the account (a reload, a cold start on a deep link) shows nothing
   pending and sends nothing until it does, then shows and sends the stored entries; another account
   never sees them (`ThreadTest.aStoredOutboxReadBeforeTheAccountIsKnownIsShownAndSentOnceItIs`,
   `anotherAccountNeverSeesTheOutboxOfThePreviousOne`).
   **An update of the app keeps it** (`StoredOutboxTest`): the outbox is stored under a mark of its own that never changes
   (`OUTBOX_MARK`), so a new contract drops the cached server data and not what was never sent. Entries are read one by
   one; one that cannot be read is kept as not sent (`OutboxEntry.UNREADABLE`) with its text, and never goes by itself. One that
   does not name its conversation is dropped: no thread could show it.
   **An attachment that is not the sender's** (`error.403.chat_attachment_not_owned`): `retry` does not send the refused
   reference again. A voice message is uploaded anew first; any other (`OutboxEntry.needsNewAttachment`) is taken back
   into the composer by `ThreadIntent.ChooseAgain`, which uploads anew the files `ThreadViewState.sentPictures` still
   holds, and the next send replaces the entry under its id (`ChatThread.resend`). Which message that is
   (`ThreadViewState.resending`) is a part of a draft with text: it survives leaving the thread and an edit. Taking a second message back puts the
   first one back first. Sends are stored in the order they were tapped (`Outbox.inOrder`). A send belongs to the chat, not to the
   screen: leaving right after it loses nothing. Once the thread is closed nothing is tried again: a post that failed for a reason that
   may pass waits until the conversation is opened. While pictures upload in one browser tab, another tab of the same
   account shows that message as not sent: only the tab that uploads knows better.
   In an app with workspaces the outbox is still one per account (a `local` cache entry), so a move between
   workspaces keeps what is unsent and its recordings. An entry carries the workspace it was written in
   (`OutboxEntry.workspaceId`) and is uploaded and posted as that one, whichever is active: nothing waits for its
   workspace to come back, but only an open conversation sends, so an entry left behind by a move goes out when its
   conversation is opened again. A thread that is still open after a move keeps what it learns in memory
   only (`WorkspaceMoveTest`).
   **Whose message it is** (`AccountChangeTest`). An entry carries its writer (`OutboxEntry.accountId`: the account the
   thread was opened for) and is uploaded and posted as that account or not at all. When another account takes over, the
   entries are held for their writer: not shown to the other, not sent, and sent when the writer is signed in again
   and opens the conversation. A send that finds the session changed, or stays refused with the account mismatch, waits
   like a transient failure and is never marked refused. A message finished on the former account's screen after the
   change is dropped. Edits, deletions, read markers and activity of such a screen are made as its account, so not made.
   Staged pictures (`MediaUploaderQueue`, whose `account` is required) belong to the account signed in when they were added;
   they live in memory with the screen, and after a change their uploads fail without a request until that account is back.
   Added while nobody was signed in, or before the session is known (`SessionManager.awaitReady()`), they are never sent.
   **An expired session** (`SessionManager.keepsUnsent`): with bearer tokens the entries and their recordings are held as after
   a change of account, and go when the same account signs in again; in a browser also after a sign-in as the same account
   that the host's vault refused (`StorageLost`). Under cookies they are deleted, because another tab's
   sign-out arrives as an expiry too, and so are a guest's, who cannot come back.
   **A sign-out** deletes the account's entries (its cache partition), its drafts and its recordings, files included
   (`LogoutHook` "chat.unsent" of `chatModule()`); no other account's. So does one the person confirmed while the session
   expired by itself (`LogoutHook.onUnsentDiscarded`). Known limits: held entries and their recordings stay on the device
   until the writer is back, without an age limit.
   **Before a sign-out:** `StapelChat.unsent` is what the signed-in account would lose (`messages`, `refused` of them,
   `hasDraft`), read from this device alone and kept current:
   `AuthConfig(confirmSignOut = { chat.unsentNow().isEmpty || askThePerson() })` (`AccountChangeTest`).
   **Unknown → ask.** `known` is false when the outbox is not read yet, cannot be read, or nobody is signed in; `isEmpty` is then
   false. `unsentNow(atMost = 1.seconds)` waits for a known answer that long and no longer, so a store that hangs does not hold
   up the sign-out. `unsent.first()` is mostly the unknown value: do not use it here.
   **Waiting and retries** (`OutboxRetryTest`). A transient failure sets `OutboxEntry.retryAt` (and
   counts `attempts`) on the conversation's queued entries: `waitingToRetry` is true until the next send
   starts. One timer per outbox sends them again, same `client_msg_id`: after 5, 10, 20, 40 and then every
   60 s, each up to a tenth shorter (by entry id, no random source). A 429 with `Retry-After` waits that
   long instead (`rateLimited`). The network coming back (`ChatDependencies.connectivity`, stapel-runtime's
   `Connectivity`; `chatModule()` binds it when present), the thread socket coming up, `ChatThread.flush()`
   and a new message send at once, except during a server-named wait; `ChatThread.retry` (the person)
   always does. Only conversations with a live thread are timed: closing the last handle, a sign-out or an
   account switch cancels, and the stored entry is sent when the thread is opened again. A refusal ends the
   retries with `failure`, and so does an error of the app's own (`TransportFailure.Unexpected`, as a call on the bare
   transport inside a delivery answers) or an unreadable file (`MediaSourceUnreadable`): waiting would not cure it
   (`AccountChangeTest`, `VoiceTest`).
   **The one limit** (`AttachmentRetryTest`): `error.503.chat_attachment_unavailable` is the server's answer to a passing
   fault and to a wrong setup alike, and the messages behind it wait. Once an entry has waited
   `ChatConfig.attachmentRetryLimit` for that answer it is marked failed and the queue goes on; `ChatThread.retry` sends
   it again with the same `client_msg_id` and the whole time. The time is the sum of the pauses between two such answers,
   none counted longer than planned and none in which the device was offline, kept in `OutboxEntry.unavailableMs`: a
   restart goes on from the sum, and neither hours offline nor hours with the app closed use it up. Each entry has its own.
6. **Markers** move forward only, the other person's too: a conversation row read late never takes one back; over the socket (`read`/`delivered`) when it is open, REST otherwise.
7. **Activity**: others' states are shown until their `ttl_s` lapses (no "stopped" event); the viewer's
   own are ignored; the viewer's same state is re-sent no faster than its ttl.
8. **Presence** comes from `participants[].online/last_seen_at` and `chat.presence.changed` — the other
   person's sockets, never this client's transport state.
9. **Inbox**: a `chat.inbox` signal for a row on the page moves it to the top with the drawn last line and
   one more unread when someone else wrote it (system lines never raise a badge); an edit, a tombstone,
   an unknown row or a cleared history refetches; a system line's words are the server's alone, so its row is read
   again (one `GET` per burst) and its last line taken; every (re)`welcome` refetches. **Paging:**
   `ChatInbox.loadMore(filter)` appends the next page by the server's anchor (rows already held are not
   repeated; `paging(filter)` says `hasMore` / `loading`); a refetch returns to the first page. **Filters:**
   `ConversationFilter` (pinned, membership, unread, search: the operation's own query parameters, nothing
   invented) gives `conversations(filter)` its own cache entry and its own paging; signals redraw the
   unfiltered list in place and refetch the observed filtered ones. `stop()` forgets the session: read
   markers, anchors and observed filters (`InboxTest.nothingOfAPreviousSessionIsObservableAfterStop`),
   and turns `running` false: `ConversationListPresenter` then drops its rows (it may outlive the screen in
   its view-model store) and loads again when the inbox is started again — by `Refresh`, `Reconnect` or the
   list being shown (`InboxTest.aStoppedInboxEmptiesTheListPresenterAndAStartedOneFillsItAgain`).
   The presenter adds `LoadMore` and `SetFilter` intents and `hasMore`, `loadingMore`, `filter` state.

10. **One thread per conversation.** `StapelChat.thread(id)` hands out a handle on a core shared by every
   open handle of that conversation: one subscription, one snapshot. `open()` starts the core once (a
   caller's cancellation does not cancel the start), `close()` releases the handle, and the last release
   closes the subscription. A core released while its start is still in flight never subscribes, so a
   screen left and reopened at once cannot hit the realtime client's one-subscription-per-stream rule
   (`ThreadLifecycleTest`). Its socket is its account's: one that is still starting when the account goes opens none
   (`Refused(Session)`) and opens it once the same account is back (`ChatConfig.viewerChanges`), one opened before the session is known waits for it, and under a cookie session an open one closes
   with the account (`ThreadSocketAccountTest`). With bearer tokens the screen closes it; it is never opened again with another
   account's token.

## Moderation and room lifecycle (0.15; each has a test in `ModerationTest`)

11. **Hidden is a revision, not a tombstone.** A hidden message (`hidden: true`) keeps its id and `seq`
   and is held with no body and no attachments, even on the author's or a moderator's REST copy (one
   placeholder everywhere; the UI draws "hidden by a moderator"). An unhide re-delivers it whole under a
   newer `rev_seq`, applied by the same revision order as an edit, so a late copy never undoes a hide or
   an unhide. A hidden message is not replyable or editable (`ChatMessage.replyable`), a reply target or
   edit on it is dropped, it is not where the thread opens, and hiding or unhiding the inbox's last line
   refetches the inbox (`aHiddenMessageStaysAsAPlaceholderAndAnUnhideRestoresItByRevision`,
   `aLateCopyNeverUndoesAHideOrAnUnhide`, `theAuthorsRestCopyOfAHiddenMessageShowsThePlaceholderToo`,
   `aHiddenMessageCannotBeRepliedToOrEditedAndTargetsOnItAreDropped`, `aHiddenMessageIsNotWhereTheThreadLands`,
   `hidingOrUnhidingTheLastLineRefetchesTheInbox`).
12. **Moved is gone.** The original of a moved message (`moved_to` set, normally also `deleted`) is purged
   like a tombstone and stays purged; its reply target and unread place go with it; a quote of it reads as
   deleted (`aMovedMessageLeavesTheThreadForGoodWithItsReplyTargetAndUnreadPlace`,
   `aMovedTombstoneIsPurgedEvenWithoutTheDeletedFlagAndStaysPurged`).
13. **Closed room is read-only.** `ThreadState.access` (`ThreadAccess`) is `RoomClosed` when the row's
   `state` is `closed`, `WriteForbidden` when `can_post` is false (closed wins), `Writable` otherwise
   (an unknown state counts as writable: the server still refuses). `chat.room.updated` on the room
   stream and `chat.inbox.room_updated` redraw the row (a hidden room leaves the list). The presenter
   refuses sends, edits, replies, voice and pictures while not writable. A send refused with
   `error.403.chat_room_closed` / `error.403.chat_write_forbidden` (REST) or `room_closed` /
   `write_forbidden` (socket) is marked failed with that code (`OutboxEntry.refusal` → `SendRefusal`),
   never retried, and the row is re-read so the composer turns read-only
   (`aClosedRoomIsReadOnlyAndAReopenGivesTheComposerBack`, `theRowSaysClosedOrNotYoursToPostIn`,
   `aRestRefusalForAClosedRoomFailsTheSendOnceRereadsTheRowAndIsNeverRetried`,
   `socketRefusalsOfTheRoomAreFailuresWithTheirCodeNotRetries`).
14. **A kick ends the thread.** The realtime client turns a kick + close 4410 into a refused stream; the
   thread then holds `ThreadAccess.Ended(ChatKickReason)`, releases its subscription and ignores later
   frames and sends. For `access_revoked` it also drops everything local: the messages, the cached
   thread, the inbox row and the conversation's outbox (voice files included). Other reasons
   (`left_conversation`, `removed_from_conversation`, …) keep the history read-only
   (`revokedAccessEndsTheThreadReleasesItsStreamAndDropsEverythingLocal`,
   `anotherKickEndsTheThreadButKeepsItsHistory`).
15. **Unknown enum values** decode to the enum's `Unknown(wire)` case (generated `WireEnum`s; hand-written
   `ChatKickReason`, `SendRefusal.Other`) (`everyNewEnumDecodesAnUnknownValueToItsUnknownCase`).

Not covered: the inbox socket carries no revoke signal, so a revoked conversation leaves the inbox only
when its thread is open (or at the next inbox refetch); opening a revoked conversation later is a plain
REST refusal, not `Ended`. A room's close carries no reason on the wire.

## Contract notes

- The socket payloads and tables are generated from the backend's own `docs/wire.json` (pinned with the
  REST schema in one `pin.json`, so the two never come from different releases;
  `GeneratedContractTest` asserts both versions). `internal/Wire.kt` only decodes them tolerantly (an
  undecodable frame is dropped, never thrown into the realtime client) and maps `MessagePayload` onto
  `ChatMessage`. `WireSeamTest` holds the seam between the two generated halves: the socket message and
  REST's `MessageResponse` name the same fields once the wire's `rest_differences` (`message_id` → `id`)
  are applied, and every socket field reaches `ChatMessage`.
- The socket message declares every key present (null where nullable); the decoder therefore requires
  `body`, `attachments`, `edited`, `deleted`, while REST's `MessageResponse` keeps them optional.
- The envelope and the protocol frames' payloads (`hello`, `welcome`, `resync`, `kick`) are
  `stapel-realtime`'s and are not generated here.
- The pinned schema has no named examples (`ChatContractExamples.all` is empty).
- 0.15 added to the socket message the required `hidden`, `hidden_by`, `hide_reason` (the last two
  filled for moderators only) and the optional `hidden_at`, `moved_from`, `moved_to`, the socket errors
  `room_closed`, `write_forbidden`, `hidden`, the kick reason `access_revoked` and the signals
  `chat.room.updated` / `chat.inbox.room_updated`.
- 0.14.1 made the conversation-list and support-queue anchors (`next_anchor` / `prev_anchor`) an opaque
  `String`; the history anchor (`seq`) is unchanged. Nothing here parsed them.

## Sends: REST or the socket (decision, 0.14.1)

Sends stay on REST. The socket can now carry them (a `send` frame, the committed row echoed as `live`
with the `client_msg_id`, a refusal answered by an `error` frame carrying it), and the client already
reads that refusal, but switching is not worth it yet:

1. **No acknowledgement.** A socket send has no answer of its own: success is the echo, refusal is an
   error frame, and silence (the frame lost with a dying socket, or accepted and still in flight) cannot
   be told apart. The outbox would need a per-entry timeout before its resend (safe:
   `client_msg_id` is idempotent), a second clock that only guesses when a send was lost. REST
   answers every request, so "waiting" and "refused" are facts, not guesses.
2. **The socket is the less available path on a phone.** It is down whenever the app is backgrounded or
   between reconnects; REST works without it. A send-over-socket-when-live, REST-otherwise hybrid doubles
   the failure modes for one saved round trip.
3. **Refusals lose detail on the socket.** REST refuses with the catalogued code (`error.400.…`), its
   `params` (e.g. which attachment is not the sender's) and the localized text from `ChatErrorCatalog`;
   the socket's error carries a terse code and a log-only message.

Revisit when the backend acknowledges a socket send (or its refusal carries the REST code and params).
The error-frame matching stays wired either way.

## Composer state (`ThreadPresenter`)

The composer, the reply target and the edit in progress are presenter state, never server state.
`ReplyTo(id)` makes the next `Send` carry `reply_to`; `StartEdit(id)` (own messages only) puts the message's
body in the composer, keeps the draft and gives it back on cancel or after the save; `Send` while editing
PATCHes the message and never posts a new one (`PresenterTest`).

## First unread (`ThreadPresenter`)

`ThreadViewState.firstUnreadSeq` is where a thread opens: the oldest held message from someone else
(not a system line, not deleted) newer than the viewer's read marker. The marker is read once, from the
first shown snapshot that has the conversation, so marking messages read while the thread is open does
not move it; history paged in later can only lower it. Null when nothing was unread (`PresenterTest`).

## Composer pictures (`ThreadPresenter`)

`Attach` stages picked pictures (ignored while `canAttach` is false: no queue, attachments off or not known yet, or an edit in progress;
those over `max_attachments` are left out);
`RetryUpload` / `RemoveUpload` act on one. `ThreadViewState.canSend`: an edit needs text; a new message
needs text or staged pictures, and every staged picture stored — a preparing, uploading or failed one
holds the send and keeps the draft (text, reply target, pictures). The send carries the attachments in
the staged order as the pinned contract's `{key, type}` (`type` `gif` for a GIF, else `image`), then the
queue is emptied. What this device drew for each sent picture stays in `ThreadViewState.localPictures` by
stored key, so the pending bubble shows it until the committed row brings the server's picture
(`UploadsTest`: no queue → nothing attaches, the send waits for every upload and keeps the order, a
failed upload keeps the draft, a refusal is not retried, a removed picture leaves the send).

`AttachAndSend` stages pictures and queues a send (`ThreadViewState.sendQueued`): it goes as soon as every
staged picture is stored, with the composer's text and reply target as they are then (the picture preview's
"Send"). The message is in the outbox from that moment under the id it will be sent by, and is shown as a row
only once its screen is gone: leaving hands the running upload over to the chat, which sends the message to the
conversation it was written in, once, and keeps no draft of it. When the upload fails then, or the app was closed
during it, the row is failed with `OutboxEntry.UPLOAD_INTERRUPTED` (`needsNewAttachment`). When another account signs in
meanwhile nothing is sent, and its owner finds the row so (`SendStaysInItsConversationTest`). On the screen, a failed upload, a removed picture, starting an edit or a manual send drops the queued send; the
draft stays. `ReplaceUpload` puts an edited picture in place of a staged one (`ChatUploads.replace`:
`MediaUploaderQueue` keeps the id and the place, restarts the upload and drops the replaced upload's late
progress; the interface default removes and re-adds at the end). An edited picture carries its pristine pick
and the edit (`PictureToSend.edited` = `PictureEdit(original, edit)`, `pristine`), and the queue exposes what it
uploads (`StagedPicture.picked`), so the UI re-opens the editor on the original, never on the flattened export
(`UploadsTest`: the queued send carries the caption and reply once stored; a failure or a removal drops it
and nothing is sent unasked; a replacement keeps id and place, uploads the new bytes and the send carries the
new reference; an edit is always of the pristine pick).

## Voice messages (`ThreadPresenter`, the outbox)

A finished recording (`stapel.audio.RecordedAudio`) is sent with `ThreadIntent.SendVoice`: the outbox
entry carries it as `OutboxEntry.voice` (`OutboxVoice`: the recording's handle id, name, media type, size,
the recorder's duration and its level trace in 64 bars), so the pending bubble plays it and draws the
waveform at once. The bytes are read and deleted through `ChatDependencies.recordings` (the recorder's
`AudioStorage`, which `audioModule()` binds; null = files, the entry keeping an absolute path, which
an update that moves the app's container breaks). In its
turn the outbox uploads the recording through `ChatDependencies.media` (`MediaPurpose.Audio`;
stapel-cdn: `POST /cdn/api/v1/upload/audio/`, reference `audio/<sha256>`), writes the reference back
into the entry (a retry never uploads twice) and posts the message with the attachment
`{key, type: "audio", duration_ms}` (the contract's `{key, type}` plus the recorded length: the send
schema admits extra properties, and the backend keeps what the client supplied when it cannot describe
the file yet). An upload with no answer, a 5xx, a 408 or a 429 waits like a transient send; another
refusal marks the entry failed with the media service's code; no uploader or a vanished file mark it
failed with `voice_upload_unavailable` / `voice_file_missing`. A stored `voice_file_missing` whose file is found (kept by
an absolute path of a directory that has moved) turns into `unknown`: the person may send it, nothing sends it by itself
(`MovedRecordingsTest`). The file is deleted when the entry leaves
the outbox (committed or discarded). `ThreadViewState.canRecord` (an uploader is bound, no edit in
progress), `voiceDraft` (a recording that ended by itself, held until `SendVoiceDraft` or
`DiscardVoiceDraft`, deleted when the presenter ends with it unsent) and `localVoices` (what this device
recorded, by `client_msg_id`, so the committed bubble keeps the recorder's duration and levels until the
server's exist; never re-derived). Tests: `VoiceTest` (upload as audio with the file's own bytes, the
sent attachment, the reply target, the file deleted on commit and on discard, no answer waits and the
stored reference is not uploaded again, a refusal fails the entry, no uploader sends nothing, the draft
cycle, editing turns recording off and keeps a draft or a recording that ends meanwhile).

### Where recordings lie, and when they go (`VoiceFilesTest`)

`StapelChat.recorder(base, conversationId)` records into `voice/<owner>/<conversation>/` of the bound `AudioStorage`, both names
being hashes: the place says whose a file is, and no path or log line names anybody. A `.state` file beside each recording is
stored before the microphone opens (without it the start fails) and renewed every 5 s while this run holds the recording.
Part of `chatModule()` and built with the graph, so it works from the sign-in form too:

- **Sign-out:** the microphone goes off (2 s at most are waited for it), everything of the account is deleted, and a `stop()` that
  answers later hands out nothing. What cannot be deleted delays no sign-out: it is tried again after 5 s and then at intervals that
  grow to 3 minutes, when the app comes to the foreground, at the next start, and before the same person records again (until then
  their recording is refused). A sign-out in another browser tab (`SessionEnd.OtherTab`): that tab erases; this one deletes only what
  it holds itself, because the account may be signed in and recording there again.
- **Another account takes over:** the recordings of messages in the outbox stay for their writer, the rest goes. After an
  expiry that keeps messages, finished recordings stay as well, until another account signs in. A guest's waiting messages and their
  recordings are held too, although a guest cannot come back.
- **A closed screen** deletes the finished recording its composer held; a voice message no outbox takes (`Outbox.add` false) is
  deleted with its file.
- **`access_revoked`:** the recordings of that conversation go, no other's. Only an open thread hears of it: a conversation that
  just disappears from the list keeps its recordings until the sign-out.
- **The next start** finishes what was cut off. With nobody signed in, everything goes that is not held for an account; with
  somebody signed in, recordings no message was made of whose state did not change for 3 minutes: another window's keep
  changing. One whose state is 24 h old or more is looked at for 90 s only, enough for another window, a hidden tab too, to renew it after the
  clock was set. Of an account's own, one that is marked as sent, or whose state is no state, goes at its sign-out only. While
  `ManagedStapelCache.holdsOthers()` is not false, recordings marked as sent stay also without a mark on their owner.
- **No answer is not "nothing there":** a storage that has listed before and answers null, or a cache that cannot say what it holds,
  deletes nothing and leaves nothing done: it is asked again.
- Nothing is deleted while the session is `Initializing`, `Undetermined` or `Erasure.Unknown`.
- **Files outside `voice/`** (`account-<id>/`: earlier versions, an app's own `AudioRecorder.start()`) go when their account signs out or
  gives up what it had not sent. Those outside any folder stay: nobody can say whose they are. Below `voice/`, folders whose names
  are no hashes are the app's own and are left alone.
- **With nobody signed in** `StapelChat.recorder` refuses; a session that does not name its account records where the recorder does.

Limits: a process that ends between the state "sent" and the stored message, or between the end of a message and the deletion of
its file, leaves the file until the sign-out; empty folders with hashed names may stay; without `startIn` in an own recorder the
files lie where it puts them and only their messages delete them; an own storage without `items` / `folders` is told to `clear()`
the account's folder, and what a closed app left in it is not found.

## What not to do

- No polling fallback, no "refresh every few seconds" when the socket is down: render
  `StapelChat.realtimeState` / `ThreadState.stream`.
- Never sort by the envelope seq or by time; never treat a signal as durable.
- No drafts on the server: the composer is presenter state.
- Do not render presence from `realtimeState`.

## Not done yet

Support queue / assign / resolve, leave / rejoin / clear and creating conversations are in the generated
API but have no repository or presenter. The inbox holds the first page only (no paging). Pictures are
uploaded through the `ChatUploads` seam and voice messages through the outbox; video and documents are not
staged yet (sent as given, `List<JsonElement>`). A voice entry restored after a process restart still
uploads (its recording is in the recorder's storage; on the web both survive a reload with
`cacheIndexedDbModule()`), but its presenter-side `localVoices` is gone: the
committed bubble then waits for the server's waveform. A restored outbox entry has no local picture (it is not persisted): its bubble shows
a tile with its state until the server's picture.

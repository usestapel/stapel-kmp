# stapel-chat-ui — seams and invariants

- **Material-free (R9), no glass:** only `stapel-ui` wrappers and slots plus the chat skin extension.
  Material reaches tests only (`skikoTest` renders every screen with `FoundationSkin` and `Material3Skin`).
- **Stateless screens:** `ConversationListScreen(ConversationListState, onIntent, selected = …)` and
  `ThreadScreen(ThreadViewState, onIntent, onBack)` take the domain presenters' state
  (`stapel.chat.presentation`) and emit their intents. Local UI state is only what the server must not
  know: the open menu, the swipe offset, the quote flash, the composer's measured height.
- **Screen table:** `ChatScreens` (`ConversationList`, `Thread`, `PeoplePicker`, `DirectOpen`; the last two have default bodies), `DefaultChatScreens`,
  `LocalChatScreens`; replaced by delegation.
- **Chat skin extension** (`ChatSkinKey` → `ChatSkin`): `palette()` (the bubble pair and the chat's own
  colours), `Backdrop` (the message area floating chrome lies over: a glass skin captures it) and
  `Floating` (the composer pill, the strips, the round button: a glass skin draws glass). The default
  (`DefaultChatSkin`) goes through the app skin's chrome (`SkinChromeKey`): the thread hosts its message
  area in `SkinChrome.Host` and `Floating` is `SkinChrome.Surface`, so under the glass skin the composer
  and strips are glass and the bubbles stay opaque, with no background picture; under docked skins it is
  flat. The thread pads by `LocalStapelTopChromeInset` (a floating bar over it) and the composer keeps
  clear of the IME / bottom safe area. This library never sees `stapel-glass` or `stapel-ui-glass`.
- **Author line** (group threads): the first bubble of another person's run carries `ChatPerson.name`, then
  `ChatPerson.subtitle` when the app gives one (" · " between, the subtitle in the meta colour, the name
  ellipsizes first); tag `ChatTestTags.author(messageId)`. Quotes, typing and previews keep the name only
  (`AuthorSubtitleTest`).
- **Swipe to reply** (`SwipeToReply`): the pulled box of a bubble is `ChatTestTags.swipeReply(messageId)` and carries
  a semantics custom action "Reply" (event `via=accessibility`), so a screen reader replies without the gesture;
  where reply is off (read-only, hidden message) there is no box and no action (`ScreensTest`; the swipe tests
  drive the tag).
- **People picker** (`PeoplePickerScreen`): behind "New message" in the list's top bar, in the list's place. The
  button is there only when the server has direct conversations and the app gives a directory
  (`ChatBrick(directoryOf = …)` / `LocalChatPeopleDirectory`). A refusal shows one neutral line, never a reason
  (`DirectChatTest`). A pick or a link answered while a dialog covers the screen opens its thread once the
  dialog closes; one whose screen was left opens nothing.
- **Links:** `/app/chat?c=<conversation id>`, `/app/chat?u=<user id>` (opens the direct conversation, whose thread
  replaces the entry) and `/chat/<conversation id>` (the alias a message push carries), each with an optional
  `message=<id>` that is scrolled to and flashed. Signed out, the same link is opened after sign-in.
- **Viewed:** a thread reports `ThreadIntent.OnScreen(true)` only as the topmost screen of a focused window; one
  covered, leaving or in a hidden tab reports false.
- **Header actions** (`ChatThreadSlots.headerActions`): the app's `IconButtonSpec`s at the end of the thread's
  header, from the conversation (null until known); empty by default.

  ```kotlin
  ChatThreadSlots(headerActions = { conversation ->
      if (conversation?.kind == ConversationResponseKind.Direct) listOf(IconButtonSpec(icon, label, onClick, event = AppEvents.Search)) else emptyList()
  })
  ```
- **Header avatar** (`ChatThreadSlots.headerAvatar`): an `AvatarSpec` from the conversation (a room's own
  picture or icon); null = the default.
- **A person or a room:** a `direct` conversation, and a `support` one of two, show the other person (picture,
  presence) in the header and the inbox row. A `group`, an unknown kind and a `membership=scope` room, two
  people included, show their title and, in the header, a room glyph.
- **Failed first load:** the error's words with a retry (`ThreadIntent.Reload`, `ChatTestTags.THREAD_ERROR`),
  titled with the row the conversation list holds (name and picture, no presence: it may be old), else a neutral title.
- **Text length** (`ThreadViewState.maxBodyLength`, capability `max_body_length`): the composer counts near the
  limit (`LENGTH_COUNTER`), over it sends nothing and says why (`TOO_LONG`); the text is never cut. Unknown
  capability = no limit.
- **Message actions** (`ChatThreadSlots.messageActions`, `ChatMessageAction`): the app adds its own items
  (a "Report", a "Forward") to every message's menu, after the built-in ones, in the same menu under every
  skin. Each action has an `id` (analytics `chat.message.action_chosen`, test tag
  `ChatTestTags.menuAction(id)`), a `label` the app resolves, an optional icon, `destructive`, `visible(message, mine)`
  (default: every message that is not hidden; own / others / hidden are the predicate's to say) and
  `onClick(message)`. An app action opens the menu even where the built-in ones are off, so a closed or
  write-forbidden room still offers it while reply, edit and delete stay off (`MessageActionsTest`).

  ```kotlin
  val report = ChatMessageAction("report", stapelString(AppStrings.Report), { message -> reports.open(message.id) }, visible = { _, mine -> !mine })
  CompositionLocalProvider(LocalChatThreadSlots provides ChatThreadSlots(messageActions = listOf(report))) {
      ThreadScreen(state, onIntent, onBack)
  }
  ```
- **Tags:** `ChatTestTags.LIST` is the conversation list screen in every state (empty too),
  `LIST_ROWS` its rows.
- **Palette** (`ChatPalette.from`, roles only, no literal): thread `surface-sunken`; own bubble
  `brand-subtle` + `text`; other bubble `surface-raised` + `text`; meta `text-muted`; quotes, read ticks
  and the send disc `brand` (glyph `text-on-accent`); chips `surface-raised` + `text-muted`; the picture
  badge on the darker of `text` / `surface`; the quote flash `brand` at 28 %; a refused send `error`.
  Proper tokens would be roles `chat-bubble-mine`, `chat-bubble-mine-text`, `chat-bubble-other`,
  `chat-bubble-other-text`, `chat-wallpaper` in the shared token source (web and mobile), not here.
- **Geometry** (the reference chat's numbers): list sides 12 dp, 2 dp between bubbles of one run and
  6 dp between runs; bubble width ≤ min(85 % of the list, 850 dp); radius 18 dp, 6 dp on the sender's
  side against a neighbour of the same run, a 7 dp S-curve tail on the last bubble of a run (mirrored
  in right to left); text and meta share the last line when the meta fits (`TextWithMeta`, the bubble
  hugs its widest line); composer pill 42.5 dp, 26 dp corners, 36 dp send disc, five lines at most;
  reply swipe triggers at 56 dp, stops at 1.35×, springs back before the reply starts. The reply swipe
  consumes only a pull toward the start (its touch slop included); a drag toward the end is never
  consumed, so the host's swipe back works from a bubble (`PanesTest` drives both on one thread).
- **Composer text:** the field keeps its own value (text, cursor, IME composition) and takes the
  presenter's `composer` only when the presenter changes it to a text the field never sent (a send
  clears it, an edit fills it); answers to earlier keystrokes are skipped, so keys typed faster than the
  presenter answers keep their order (`ComposerInputTest`). The round send / voice buttons clip their
  ripple to the circle.
- **Composer keys (contract):** the stapel-ui composer keyboard canon on every target: a hardware Enter
  or NumPadEnter sends when `canSend` (on touch layouts too: a tablet with a keyboard); Shift, Ctrl and
  Cmd+Enter break the line at the caret (replacing the selection); an on-screen keyboard's Enter is a new
  line and sending is the button's; nothing is sent during an IME composition or for a blank draft; Alt+Enter
  is the field's. Cmd/Ctrl+V under a pointer also asks for clipboard pictures. `ComposerKeysTest`.
- **Embedding:** `ChatComposer(text, onTextChange, onSend, modifier, canSend)` is the thread's composer
  (same islands, geometry, skin, keys and `ChatThreadSlots` composer slots) for a discussion drawn inside
  an app's own screen; no reply strip, pictures or voice. An embeddable message list is not offered yet.
- **To latest:** the count on the to-latest button is the others' bubbles above the newest seen `seq`,
  where seen is matched to visible rows by key, not by index. New rows are followed from the bottom: the
  decision waits for the layout that holds them and anchors on the row last seen at the bottom (by key), so
  a burst arriving between two layouts ends on its last message, above the composer (`LatestCountTest`).
- **Seams left to the app** (`ChatThreadSlots`, `ChatBrick(slots = …)`): `composerLeading` (attach),
  `composerIdle` (in the send button's place while empty; when filled it replaces the built-in voice
  button), `attachment` (every attachment that is not `image`/`gif`/`audio`: video, documents), `onOpenImage` (a full-screen viewer), `systemText`
  (words for system markers), `systemLineAction` (from a marker, what tapping that system line does: the line
  becomes a button in the accent colour; a marker it does not answer stays plain text; `SystemLinesTest`). Nothing is drawn for an empty slot, except `attachment`: a file nobody
  renders is a chip with its name and type. Video is not here (the picture editor is, below).
- **"Attachment unavailable"** (`AttachmentsWithoutLinkTest`, story `thread.attachments_unavailable`), one wording for
  every type, with the name when it is known. Said when the server withholds the link (`AttachmentResponse.isLinkWithheld`),
  when it says the file is gone (`isFileGone`) and when a picture's or a recording's link answers 404 or 410. A picture
  is then the same chip (`ChatTestTags.attachment(messageId, index)`): no request, no tap, not in the viewer; the message's
  other pictures keep their index. A voice message says it in place of its length and its button is off. 404 and 410
  are final: the address is not asked for again while the screen lives. Only the file's own address decides (`href`; each
  of the sizes when there is none): a missing size says "Could not load" and can be asked for again. The app's `attachment` slot is still called for
  its types and checks `isUnavailable`; the library opens no video or document, so it never learns of a 404 of theirs.
  Another link, coming with a later update, brings the usual view.
- **A picture that did not load** for another reason (no network, 5xx, a refusal) says "Could not load" and "Try again"
  (`ChatTestTags.pictureRetry`); in the viewer it says so without the button, opening it again asks again.
- **A row of the list** has one accessible name: title, last message, unread count, time; the avatar and the badge add none.
- **Sending pictures and voice are switches of the app:** `ChatBrick(sendPictures = false, sendVoice = false)`, both
  on by default, whatever is bound (`StapelBrick.axes`, `nav-manifest.json`). Off: no button, the presenter refuses
  the intent (`ThreadViewState.canAttach` / `canRecord` false) and the microphone is never asked for. What others
  send is shown and played as before (`SendAxesTest`). On: each still needs its parts bound and the server's
  `attachments`. An app that replaces the bound `StapelChat` sets both in its `ChatConfig` too.
- **Playing without recording:** voice bubbles need an `AudioPlayers` only. Keep `audioModule(…)` bound (it is the
  players' module as well; playing never touches the microphone), pass `sendVoice = false`, and on Android take the
  permission out of the app's manifest
  (`<uses-permission android:name="android.permission.RECORD_AUDIO" tools:node="remove" />`, stapel-audio-platform's
  MODULE.md, which also says what stays on iOS).
- **Pictures:** the attach button (paper clip, `ChatTestTags.ATTACH`) is drawn only when
  `LocalStapelImagePicker` is available and the presenter can attach (an upload queue is wired, the server is
  known to take attachments, no edit in progress) and `composerLeading` is empty (the app's slot wins). When
  the message holds as many pictures as it takes, the button is disabled and a line under the thumbnails says
  how many that is (`ChatTestTags.ATTACH_LIMIT`, `chat.ui.attach.limit`). Picked
  pictures are staged above the pill as 64 dp thumbnails with their phase (preparing spinner, upload
  bar, failed: an `error` border and retry when retryable; remove on every one; the phase is the
  thumbnail's state description). The send disc shows with text or a staged picture and is enabled
  only when `ThreadViewState.canSend`. Under a pointer Cmd/Ctrl+V also asks the picker's
  `fromClipboard()` (the text paste still happens). Bubbles: pictures at their aspect (0.6–2), at most
  240 dp wide, inset 1 dp with corners following the bubble's (2 dp between stacked pictures); a
  picture-only bubble carries time and ticks in the dark translucent badge (`ChatPalette.mediaScrim`,
  the darker of `text` / `surface` at 55 %) at the bottom end. A pending send shows the pictures this
  device holds (`ThreadViewState.localPictures`) with the sending clock. Tapping a picture opens
  `stapel-ui`'s `StapelMediaViewer` over every picture of the thread (committed in order, then pending
  local ones) at that picture — a window overlay: under the app shell it covers the whole window (both
  panes, the bars, the rail), hosted bare it covers the thread screen; `onOpenImage` replaces it for
  committed pictures.
- **Preview and editing before a picture goes** (`stapel-image-editor`, optional at run time): only when
  `LocalChatImageEditRenderer` holds an `ImageEditRenderer` (`ChatBrick` provides the graph's, bound by
  stapel-image-codec's `imageCodecModule()`; `getOrNull`, the same optional-seam shape as the recorder and
  the uploader). Without one nothing changes: every pick is `ThreadIntent.Attach`, thumbnails are not
  buttons, no preview exists. With one: a pick of exactly one picture (the attach button or a paste) opens
  the preview (`ImageConfirmOverlay`: the picture large, back, crop, draw, cancel, "Send"); confirming is
  `ThreadIntent.AttachAndSend` — the picture (the pristine pick for an empty edit, else the export with
  `PictureEdit(pristine, edit)` and a 512-px inline `data:` preview of the export for the thumbnail and the
  pending bubble) is staged and the composer is sent with its text once every staged picture is stored
  (reference behaviour: a confirmed picture is sent). Several pictures are staged as before. A staged
  thumbnail the queue keeps (`StagedPicture.picked`) is a button ("Edit photo") opening the same preview
  ("Done") on the pristine pick with its stored edit, never on the flattened export; a changed edit is
  `ThreadIntent.ReplaceUpload` (the upload restarts in place), an unchanged confirm (same edit, or still
  empty) sends nothing. Cancel or back stages nothing. The preview is a `StapelOverlay` (whole window under
  the shell's host, the thread screen bare) with no back of its own: platform back reaches the editor
  (discard confirmation when changed) and the preview's own handler; the screen reports it like the viewer,
  so the host's swipe back is off while it is open. Hoisted as `ChatPictureConfirmState`
  (`ThreadScreen(pictureConfirm = …)`; `openPicked` / `openStaged` take an already decoded
  `EditablePicture`, which is how stories keep the first frame effect-free). A file the device cannot
  decode skips the preview (a fresh pick is sent as it is). The caption is the composer's text: the preview
  has no caption field of its own.
- **One conversation at a time** (`ConversationChangeTest`): `ThreadScreen` given the state of another conversation
  starts anew. A recording under way is discarded without a word and nobody gets it: the composer that recorded is
  gone, the new one is idle. An open preview closes, a hoisted one included, and a picture picked for the conversation before is dropped.
  `ChatConversations` keys the whole thread by the conversation and the account.
- **Voice messages** (`ChatAudio`, `LocalChatAudio`; `ChatBrick` binds the graph's `AudioRecorder` /
  `AudioPlayers` from stapel-audio-platform's `audioModule()`, `maxVoiceDuration`, `onOpenSettings`).
  `ChatConversations` records through `StapelChat.recorder(recorder, conversationId)`, so that a sign-out or a revocation finds the
  recording (`VoicePlaceTest`); an app that mounts `ThreadScreen` itself passes the same in `ChatAudio(recorder = …)`.
  The voice button (`ChatTestTags.MIC`, 42.5 dp, outside the pill at the end) shows while the composer
  is empty (no text, no staged picture, no edit), the recorder is `available` and the presenter
  `canRecord`; it fades and expands / shrinks horizontally in 300 ms. One continuous touch gesture
  (`ChatVoiceState`, hoisted like a scroll state; `ThreadScreen(voice = …)`). **The permission, with the
  app's permissions layer** (`ChatAudio.permissions`; `ChatBrick` takes the graph's `Permissions` with
  `getOrNull`, the same optional-seam shape as the recorder): every press is
  `permissions.request(ChatVoicePermission)` (`chat.voice`, microphone, essential — asked on every press,
  never suppressed); already allowed starts at once under the finger; allowed through a prompt starts a
  locked recording (the prompt took the finger away; nothing is sent unseen); a refusal is the layer's own
  step (open the settings through the layer, or not now) and nothing starts. **No press ends in silence**
  except after the person's own "not now": a refusal of the system prompt, settings that could not be opened (a
  browser: where to allow the microphone by hand), a microphone nobody can give and a system that does not say where the
  permission stands (the next press asks again) are the line above the composer
  (`ChatTestTags.VOICE_HINT`), for 8 s ("Hold to record" 4 s), longer when the system asks for more time, inside a
  live region that is always there (`VOICE_NOTICE`). The layer's copy is overridden by the chat's
  under `stapel.permissions.chat.voice.<ask|denied_soft>.<title|rationale>` (`ChatPermissionKeys`, en + ru,
  in `ChatUiBundle`). While the thread's snackbar shows a message the layer's prompts are held
  (`Permissions.hold()`). **Without the layer** (the fallback, unchanged): down asks the recorder's
  permission without prompting — granted starts at once, can-ask shows the system prompt and does not
  start, refused for good shows an explanation with "Open settings" when the app gave `onOpenSettings`,
  never a dead button; held, the button grows 2× through a graphics layer (1.5× at the cancel; layout never
  changes), accent with the arrow, follows the finger clamped to 96 dp toward the start and 80 dp up,
  springs back (medium stiffness) after; the pill is covered by the recording pill (error-role dot
  blinking 1 → 0.15 in 600 ms, still under reduced motion; `m:ss,cs` timer from the recording's elapsed
  time; "Slide to cancel" moving at half the finger's speed and fading with the cancel progress); 96 dp
  toward the start (mirrored in right to left) arms a sticky cancel, release then discards; 80 dp up
  locks (the 32 dp lock badge at −52 dp hints it), the button docks as send and "Cancel" replaces the
  hint; release sends; too short says "Hold to record". A recording that ends by itself — an
  interruption, the app going to the background (also when locked), or `ChatAudio.maxDuration`
  (default 5 minutes) — becomes the composer's voice draft (delete / play / send), never sent unseen. So does one
  whose panel something takes away (`RecordingInSightTest`): an edit (the draft is back once it is saved or cancelled),
  an opened picture, a dialog or a sheet of the navigation host over the thread (not another pane beside it), a picker
  opened by "choose again", a thread that turns read-only; one too short to be a message is
  dropped with "Hold to record", as on a release. A reply leaves the recording running and goes with it;
  the message menu leaves it running too. The panel stays until the recorder has answered a stop or a cancel; meanwhile neither a second
  "Cancel" nor a press does anything. One still running when the composer leaves the screen is discarded. Under a pointer a click starts a
  locked recording; the button's click action does the same for a screen reader. The composer row keeps
  the pill's measured height in every state: the pill stays laid out, invisible and inert, under what
  covers it.
- **Voice bubbles** (`audio` attachments; a pending send's `OutboxEntry.voice`): 200 dp; a 40 dp accent
  disc (play / pause, a spinner while loading, retry after a failed load; `Failed(Unsupported)` says the
  device cannot play the format — the desktop cannot play `.m4a`, a platform limit); the waveform 22 dp
  high: the server's strip (`preview_kind` `waveform`, `preview_b64`) drawn at once and tinted played /
  unplayed at the position (stretched to the box; the strip is expected to be a transparent mask, as
  ffmpeg's `showwavespic` draws it), else the recorder's own levels (`ThreadViewState.localVoices` /
  the outbox entry) as bars (3 dp, 2 dp gaps, radius 1, height 0.06 + 0.94·level, played at the text
  colour, unplayed at 35 %), else a flat line; a tap or a drag on it seeks and consumes the whole
  gesture, so neither the reply swipe nor the host's swipe back starts there (`PanesTest`); the length
  (`duration_ms`, else the recorder's, else the player's; the position while playing), the 1× / 1.5× /
  2× step only where `AudioPlayers.speedSupported`, time and ticks at the end. Each bubble holds a
  player from the screen's `VoicePlayback` (by voice id, kept while scrolled away, closed with the
  screen); the players' coordinator lets one sound at a time, so the other bubble shows paused.
- **People** (`ChatPeople`, `LocalChatPeople`): the chat backend knows ids only; an unknown person is
  "Name unavailable" with the person glyph, never an id. Avatars (list rows, the thread header) take one
  ladder: the counterpart's picture (the image ladder variant for the avatar size, as `StapelAvatar`
  requests it), else initials of a known name or of the room's title, else the person glyph; a room's header: the room glyph.
- **Header:** the skin's top bar through `StapelPage(title, subtitle, avatar, navigation)`: back (when
  given), the conversation's avatar (`ChatTestTags.HEADER_AVATAR`), the title and the status line
  (transport word, typing, presence). Under the shell's top bar the page hands title, status line and
  avatar to the shell's bar (`StapelScreenTitle`'s chrome title); no header is hand-built here.
- **Clock** (`ChatClock`, `LocalChatClock`, `ProvideChatClock`): times and day chips use the app's
  `Clock` and `TimeZoneProvider` (no ambient time); without a moment, day chips name dates.
- **Transport:** the header says "Connecting… / Catching up… / Reconnecting…" from the thread's stream;
  a refused stream or the aggregate's degradation (never connected, reconnecting for long) is a banner
  with "Reconnect" where retrying can help. Presence comes from the participants, never the transport.
- **Navigation:** one destination, `chat.conversations` (`chat`, top, members, order 25), equal to the
  web pair and the pinned registry; the thread is the same destination with `?c=<conversation id>`,
  pushed as a drilled entry above the list. The host's pure pane split therefore puts the list (the tab
  root) in the list pane and the thread in the detail pane from the tablet breakpoint, over the list on
  a phone; no manifest field, no second destination.
- **Two panes** (`ChatConversations`): the list highlights `LocalPaneLayout.current.selected` (null on
  a phone); a row tapped in two panes opens its thread with `Navigator.replace(…, twoPane = true)` —
  one reduction, a fresh entry replacing whatever the detail pane holds (back returns to the list); the
  open row tapped again does nothing; on a phone a row is a plain push. The thread's back arrow is
  `PaneLayout.showsBack` (none as the first detail screen). A link `?c=<id>` opens `[list, thread]` in
  the conversations tab (stapel-navigation's `syntheticStack` pairs a drilled route with its tab's
  default route), so it sits beside the list on a tablet and back reaches the list on a phone. A width
  change keeps the thread, its scroll position and draft (the entry is the same; the composer is
  presenter state). While the picture viewer is open the screen calls `DisableSwipeBack` (for a bare
  host; under the shell the overlay host turns the swipe off too); platform back closes the viewer first.
  Proven by `PanesTest` (real presenters over a scripted transport in a real `StapelNavHost`).
- **First unread:** a thread opens so that `ThreadViewState.firstUnreadSeq` (the oldest message from
  someone else newer than the viewer's read marker as it stood at open) is visible 24 dp below the top
  when there is room, else at the bottom; once per screen (kept across width and configuration
  changes); new messages are followed only while the list is at the bottom.
- **Deterministic first frames:** what the thread draws is a function of its state and the current
  measure pass, never of when a coroutine runs. The composer is measured first and the list laid out
  under it in the same pass (`SubcomposeLayout`; no height remembered from an earlier frame), the
  first-unread landing is asked for from the list's measure pass (`requestScrollToItem`, nothing when
  the list is already where the landing would put it), and following the newest row does not scroll a
  list already on it. (The gallery's recorder runs every effect before it reads a picture, so no
  baseline depends on load either way.)
- **Descriptor:** `stapel.chat.ui.di.ChatBrick(people, slots, realtime, pageSize, screens)`:
  `realtimeModule` (unless `realtime = null`) and `chatModule`, the destination, strings, error texts
  and presenter factory; no session of its own. `nav-manifest.json` is exported from it.
- **Realtime host:** sockets open beside the environment's `chat` endpoint (`https` → `wss`, same host and
  port), so a chat service on a host of its own is that endpoint entry and nothing more. Sockets on another host
  than the chat REST API: replace the bound `StapelChat` (`stapelApp { overrides(…) }`) with one whose
  `ChatConfig.socketBaseUrl` names it, pass `ChatBrick(realtime = null)` and install
  `realtimeModule(origins = apiOrigins(environment, extraOrigins = …))`.
- **Strings:** `ChatBrick` registers `ChatUiBundle` and the editor's `ImageEditorBundle` (an app wiring the
  screens by hand registers both). `ChatUiBundle` (en, ru): the web pair's keys and sentences (`ChatStrings`) plus mobile-only
  keys under `chat.ui.*` (`ChatUiStrings`). The web's "never connected" sentence promises polling and is
  not used. Error texts: the contract's English and a Russian catalog (`ChatErrorTextsRu`).
- **Capability retries:** a failed capabilities read is retried only while a thread is being viewed
  (`ChatThread.setViewing`, which the brick's thread screen sends) in the foreground, after 30 s doubling to 5 min.
- **Clipboard:** "Copy" writes through `LocalClipboardManager` (deprecated, the only common text path).
- **Tested (pictures):** `PictureEditTest` with a fake renderer — no renderer: a pick is staged at once and
  a thumbnail is not a button; one pick opens the preview and "Send" stages the untouched pick; an edited
  pick goes as the export carrying its original and edit; cancel stages nothing; several picks are staged
  without the preview; a thumbnail re-opens the pristine pick with its stored edit, an unchanged confirm
  replaces nothing and a further turn replaces it with the edit applied to the pristine pick. `PanesTest` —
  the preview covers the whole window (both panes) at tablet width under an overlay host; the caption
  travels with the confirmed picture over the real presenter; back with an unsaved edit keeps the editor,
  swipe back is off under the preview, platform back closes only the preview, and reply swipe and swipe back
  work again after.
- **Tested (permission layer):** `VoicePermissionsTest` over a real `Permissions` with a fake platform —
  already allowed records under the finger with no prompt and the recorder's API unused; the scenario's ask
  step then a grant starts a locked recording; a refusal shows the layer's refusal step, settings open
  through the layer, nothing starts and no chat line shows; the essential scenario shows its step on every
  press; misconfigured says unavailable; a refused or closed system prompt, unopenable settings and a recorder
  that refuses are said; a press records after the page around the thread changed; `StapelPermissionsHost` draws the chat's own title and rationale.
- **Tested:** the voice rules above (`VoiceTest` with fake recorder and players: no recorder or no
  `canRecord` → no button; press-release sends; a slide cancels and stays cancelled; a short slide still
  sends; right to left mirrors the cancel; lock then the button sends; lock then Cancel discards; too
  short sends nothing; can-ask prompts and does not start; refused for good offers the settings; the row
  height is equal idle / recording / sliding / locked; an interruption and the chat's limit stage a
  draft; the draft's send and delete; a pointer click locks; one voice at a time; failures and the
  unsupported format; the speed step only where supported) and in `PanesTest` (the waveform drag seeks
  and neither replies nor goes back; the position survives scrolling away); the panes and gestures above (`PanesTest`); the landing point (`PresenterTest` in the
  domain, `PanesTest` on screen); rows open threads and never show ids; the degradation line offers reconnect; the send
  button only with text; Enter sends under a pointer, Shift+Enter and touch Enter do not; edit/delete
  only on own messages; retry/discard of a refused send; the strips and their cancel; a missing quote
  says earlier or deleted; the newest visible `seq` is reported; no unresolved key at 200 % text in en
  and ru with both skins; the meta's inline / below rule; runs, tails and day chips; no polling promise.
- **Not done:** a Russian error catalog; a live level meter while recording (the reference dropped it
  as noise); a voice message's own bubble keeps the recorder's waveform only for this session (after a
  restart it waits for the server's strip); the committed bubble plays the server's link (`href`), so the
  phone downloads its own recording once more after sending; an "unread" divider; landing on an unread message older than the held
  page (the oldest held one is used); no platform picker or clipboard reader ships here (the app
  provides them). Wide-window baselines: `panes.thread_beside_list` (the conversations destination in
  the app shell, phone and a 1024 dp tablet state: rail, list, thread beside it, the shell's bar with
  the avatar and status line).
- **Do not:** add Material, Coil or glass; write literal user-facing text or colours; navigate from a
  screen; poll when the socket is down.
- **Moderation and room lifecycle** (`ModerationScreensTest`, stories `thread.hidden`, `thread.closed`,
  `thread.write_forbidden`, `thread.refused_room`, `thread.left`, `thread.revoked`): a hidden message is a
  bubble with `chat.ui.hidden` in italic meta colour, with no reply, copy, edit or delete and no reply
  swipe; a quote of a hidden message says the same, a quote of a purged (deleted or moved) one says deleted.
  A thread that is not writable (`ThreadState.access`) replaces the composer with one centred line in the
  `Floating` pill (`ChatTestTags.READ_ONLY`: `chat.ui.read_only.closed|forbidden`,
  `chat.ui.ended.left|removed|other`) and its bubbles offer copy only. A send refused as room closed / write
  forbidden carries its reason under the bubble (`ChatTestTags.pendingReason`,
  `chat.ui.pending.room_closed|write_forbidden`, `error` colour), and so does every other refusal: the error
  catalog's text for its code, or `chat.ui.pending.other` for a code nothing describes. An attachment that is not the
  sender's (`chat.ui.pending.attachment`) is numbered from 1, though the server's `index` is from 0, and asks for another
  upload. A refused or waiting send with text offers "Copy text" (`ChatTestTags.PENDING_COPY`). That refusal offers "Choose
  again" (`PENDING_CHOOSE_AGAIN`: the text back in the composer, and the picker unless the files are at hand), or "Upload
  again" for a voice message; a message that could not be read or lost its recording offers no retry. A picture this
  device cannot draw any more is a tile, "waiting to send" or "not sent" (story `thread.unsent_reopened`). A send waiting to be
  retried (`OutboxEntry.waitingToRetry`, story `thread.waiting`) is not an error: a muted marker
  (`ChatTestTags.pendingWaiting`), no sending clock, and `chat.ui.pending.waiting` in the meta colour under
  the bubble; tapping offers "Try again" (sends at once) and "Delete". `access_revoked` is terminal: the body is one empty state (`ChatTestTags.ENDED`,
  `chat.transport.revoked`) with neither history nor composer.

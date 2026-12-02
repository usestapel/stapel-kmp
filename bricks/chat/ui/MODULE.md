# stapel-chat-ui — seams and invariants

- **Material-free (R9), no glass:** only `stapel-ui` wrappers and slots plus the chat skin extension.
  Material reaches tests only (`skikoTest` renders every screen with `FoundationSkin` and `Material3Skin`).
- **Stateless screens:** `ConversationListScreen(ConversationListState, onIntent)` and
  `ThreadScreen(ThreadViewState, onIntent, onBack)` take the domain presenters' state
  (`stapel.chat.presentation`) and emit their intents. Local UI state is only what the server must not
  know: the open menu, the swipe offset, the quote flash, the composer's measured height.
- **Screen table:** `ChatScreens` (`ConversationList`, `Thread`), `DefaultChatScreens`,
  `LocalChatScreens`; replaced by delegation.
- **Chat skin extension** (`ChatSkinKey` → `ChatSkin`): `palette()` (the bubble pair and the chat's own
  colours), `Backdrop` (the message area floating chrome lies over: a glass skin captures it) and
  `Floating` (the composer pill, the strips, the round button: a glass skin draws glass). The default
  (`DefaultChatSkin`) is flat. This library never sees `stapel-glass` or `stapel-ui-glass`.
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
  reply swipe triggers at 56 dp, stops at 1.35×, springs back before the reply starts.
- **Seams left to the app** (`ChatThreadSlots`, `ChatBrick(slots = …)`): `composerLeading` (attach),
  `composerIdle` (voice, in the send button's place while empty), `attachment` (every attachment that
  is not `image`/`gif`: voice, video, documents), `onOpenImage` (a full-screen viewer), `systemText`
  (words for system markers). Nothing is drawn for an empty slot; an attachment nobody renders is the
  neutral "Attachment" line. Recording, video and the image editor are not here.
- **Pictures:** the attach button (paper clip, `ChatTestTags.ATTACH`) is drawn only when
  `LocalStapelImagePicker` is available and the presenter can attach (an upload queue is wired, no edit
  in progress) and `composerLeading` is empty (the app's slot wins); never a dead button. Picked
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
  local ones) at that picture, over the thread screen; `onOpenImage` replaces it for committed pictures.
- **People** (`ChatPeople`, `LocalChatPeople`): the chat backend knows ids only; an unknown person is
  "Name unavailable" with the person glyph, never an id.
- **Clock** (`ChatClock`, `LocalChatClock`, `ProvideChatClock`): times and day chips use the app's
  `Clock` and `TimeZoneProvider` (no ambient time); without a moment, day chips name dates.
- **Transport:** the header says "Connecting… / Catching up… / Reconnecting…" from the thread's stream;
  a refused stream or the aggregate's degradation (never connected, reconnecting for long) is a banner
  with "Reconnect" where retrying can help. Presence comes from the participants, never the transport.
- **Navigation:** one destination, `chat.conversations` (`chat`, top, members, order 25), equal to the
  web pair and the pinned registry; the thread is the same destination with `?c=<conversation id>`.
- **Descriptor:** `stapel.chat.ui.di.ChatBrick(people, slots, realtime, pageSize, screens)`:
  `realtimeModule` (unless `realtime = null`) and `chatModule`, the destination, strings, error texts
  and presenter factory; no session of its own. `nav-manifest.json` is exported from it.
- **Strings:** `ChatUiBundle` (en, ru): the web pair's keys and sentences (`ChatStrings`) plus mobile-only
  keys under `chat.ui.*` (`ChatUiStrings`). The web's "never connected" sentence promises polling and is
  not used. Error texts: the contract's English only (a Russian catalog is not shipped yet).
- **Clipboard:** "Copy" writes through `LocalClipboardManager` (deprecated, the only common text path).
- **Tested:** rows open threads and never show ids; the degradation line offers reconnect; the send
  button only with text; Enter sends under a pointer, Shift+Enter and touch Enter do not; edit/delete
  only on own messages; retry/discard of a refused send; the strips and their cancel; a missing quote
  says earlier or deleted; the newest visible `seq` is reported; no unresolved key at 200 % text in en
  and ru with both skins; the meta's inline / below rule; runs, tails and day chips; no polling promise.
- **Not done:** a wide-screen split (list beside thread), a jump to the first unread on open, the
  header's avatar, a Russian error catalog; the viewer covers the thread screen, not app chrome around it
  (an app host's bars stay); no platform picker or clipboard reader ships here (the app provides them).
- **Do not:** add Material, Coil or glass; write literal user-facing text or colours; navigate from a
  screen; poll when the socket is down.

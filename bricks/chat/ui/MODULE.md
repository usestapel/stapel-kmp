# stapel-chat-ui — seams and invariants

- **Material-free (R9), no glass:** only `stapel-ui` wrappers and slots plus the chat skin extension.
  Material reaches tests only (`skikoTest` renders every screen with `FoundationSkin` and `Material3Skin`).
- **Stateless screens:** `ConversationListScreen(ConversationListState, onIntent, selected = …)` and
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
  reply swipe triggers at 56 dp, stops at 1.35×, springs back before the reply starts. The reply swipe
  consumes only a pull toward the start (its touch slop included); a drag toward the end is never
  consumed, so the host's swipe back works from a bubble (`PanesTest` drives both on one thread).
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
  "Name unavailable" with the person glyph, never an id. Avatars (list rows, the thread header) take one
  ladder: the counterpart's picture (the image ladder variant for the avatar size, as `StapelAvatar`
  requests it), else initials of a known name or of the room's title, else the person glyph.
- **Header:** hosted bare (no app chrome naming screens), the thread draws its own header — back (when
  given), `StapelAvatar`, the title and the status line. Under the shell's top bar the title goes to
  the bar and no avatar is drawn: `TopBarSpec` has no avatar and the chrome title is text only.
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
  a phone); a row tapped while a thread is open beside the list pops the detail pane first, so the new
  thread replaces it (back returns to the list); the open row tapped again does nothing. The thread's
  back arrow is `PaneLayout.showsBack` (none as the first detail screen), plus a thread alone on screen
  (a link opened without the list), whose back opens the list. A width change keeps the thread, its
  scroll position and draft (the entry is the same; the composer is presenter state). While the
  picture viewer is open the screen calls `DisableSwipeBack`; platform back closes the viewer first.
  Proven by `PanesTest` (real presenters over a scripted transport in a real `StapelNavHost`).
  Limits, both in the navigation model: the split pairs the thread with the list only when chat is the
  selected tab's root; a link `?c=<id>` opens the thread on the root layer above the current tab
  (`syntheticStack` gives the route alone), so on a tablet it sits beside that tab's root, not beside
  the chat list.
- **First unread:** a thread opens so that `ThreadViewState.firstUnreadSeq` (the oldest message from
  someone else newer than the viewer's read marker as it stood at open) is visible 24 dp below the top
  when there is room, else at the bottom; once per screen (kept across width and configuration
  changes); new messages are followed only while the list is at the bottom.
- **Descriptor:** `stapel.chat.ui.di.ChatBrick(people, slots, realtime, pageSize, screens)`:
  `realtimeModule` (unless `realtime = null`) and `chatModule`, the destination, strings, error texts
  and presenter factory; no session of its own. `nav-manifest.json` is exported from it.
- **Strings:** `ChatUiBundle` (en, ru): the web pair's keys and sentences (`ChatStrings`) plus mobile-only
  keys under `chat.ui.*` (`ChatUiStrings`). The web's "never connected" sentence promises polling and is
  not used. Error texts: the contract's English only (a Russian catalog is not shipped yet).
- **Clipboard:** "Copy" writes through `LocalClipboardManager` (deprecated, the only common text path).
- **Tested:** the panes and gestures above (`PanesTest`); the landing point (`PresenterTest` in the
  domain, `PanesTest` on screen); rows open threads and never show ids; the degradation line offers reconnect; the send
  button only with text; Enter sends under a pointer, Shift+Enter and touch Enter do not; edit/delete
  only on own messages; retry/discard of a refused send; the strips and their cancel; a missing quote
  says earlier or deleted; the newest visible `seq` is reported; no unresolved key at 200 % text in en
  and ru with both skins; the meta's inline / below rule; runs, tails and day chips; no polling promise.
- **Not done:** a Russian error catalog; the viewer covers the thread screen (the detail pane in two
  panes), not the list pane or app chrome (covering both needs a `Presentation.Cover` destination the
  pinned registry does not have, or a window-level overlay the substrate does not offer); the header
  avatar under the shell's bar; an "unread" divider; landing on an unread message older than the held
  page (the oldest held one is used); no platform picker or clipboard reader ships here (the app
  provides them). Wide-window baselines: the story harness renders the phone frame only (no width per
  story or state), so the two-pane layout is proven by `PanesTest`, not by screenshots.
- **Do not:** add Material, Coil or glass; write literal user-facing text or colours; navigate from a
  screen; poll when the socket is down.

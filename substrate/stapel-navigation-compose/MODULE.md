# stapel-navigation-compose — module map

- **Provides:** `NavContribution` / `navContribution { destination<R>(…); embed(…) }` /
  `overriding`, `ScreenScope` (navigator, destination, entry, `PageSlot`), `EmbedScope`,
  `EmbedSlot` (chrome slots, for the shell), `LocalNavigator`, `rememberStapelNavigator`,
  `StapelNavHost`, `OverlayHost` + `DefaultOverlay`, `ResultEffect`, `NavBackInterceptor`,
  `LocalPaneLayout` (the current two-pane split, for selection), `DisableSwipeBack`, `WebHistory`.
- **Seams:** `OverlayHost` (the shell draws sheets with its skin), `unavailable` / `waiting` slots
  of the host, `NavContribution.overriding` (replace one screen of an installed library).
- **Invariants:** the engine is hidden (`EngineHiddenTest` reads the committed ABI dumps); every
  entry has its own saveable state and `ViewModelStoreOwner`, destinations sharing a `FlowId` share
  one owner; state lives while the entry is on *any* stack (tab switches keep it) and is released
  when it leaves the last one; the navigator's state is saved with the process (`NavStateCodec`);
  platform back (Android back, iOS edge swipe, desktop Esc — all via navigationevent) ends in
  `navigator.back()`; a sheet handles back itself.
- **Analytics:** this rank has no analytics seam (no `stapel-ui`): `StapelNavHost(onSwipeBack)` reports a
  committed phone swipe back to the host's owner (the shell records `shell.back.committed`); the
  unskinned fallback sheet's scrim tap is an unrecorded dismissal.
- **Engine notes:** `NavDisplay` takes our own `StackEntry` as its key type (measured: the
  JetBrains `navigation3-ui` 1.2.0 `NavDisplay` is generic over `T : Any`, no `NavKey` needed);
  dialogs use the library's `DialogSceneStrategy`, sheets our own `OverlayScene`, list-detail our
  own `Scene` (stable `Scene`/`SceneStrategy` API of `navigation3-ui` 1.2.0, no opt-in; the
  Material `adaptive-navigation3` list-detail strategy is not used — this module is Material-free).
- **Two panes:** `StapelNavHost(width = …, windowWidth = …)`; from `WidthClass.Tablet` up the shown
  stack is drawn by the pure split (`NavState.panes`, stapel-navigation): the list part's top in a
  fixed-width list pane on the start side (`PaneMetrics`: 350 dp, 450 dp above a 1100 dp window),
  the detail part's top beside it, or `detailPlaceholder`; a cover/dialog/sheet over both. In the wide
  layout each pane is drawn through `StapelNavHost(paneFrame)` (`PaneFrame`: the pane's role, its top
  entry or null for the placeholder, its content; default `PlainPaneFrame`), the seam the shell uses for
  a bar per pane. One
  scene (`PaneScene`) exists at every width and its key ignores the width: crossing the breakpoint
  re-lays the same scene out instead of switching scenes (measured: switching scenes on a width
  change while the stack stays put left the display blank after a later back, intermittently; the
  inversion "scene only when wide" fails the flip tests). Entry content is movable inside the engine
  (measured: Navigation 3 1.2.0's scene setup decorator wraps entries in `movableContentOf`), so a
  flip keeps presenters, saved state and plain `remember` state (UI test counts births across six
  flips and checks the `NavState` instance is untouched). `LocalPaneLayout.current.selected` names
  the entry open in the detail pane, for the list to highlight.
- **Swipe back (phone):** a horizontal drag from anywhere on a screen with one below it goes back
  after 96 dp of travel start → end (mirrored in RTL), only while |dx| > 1.5·|dy|. It is observed in
  the final pointer pass without consuming: a child that consumed the drag (a horizontal scroller,
  a swipe-to-reply, a vertical list) wins for the rest of the gesture. It fires through the
  navigationevent dispatcher (a `DirectNavigationEventInput` of the host), the same channel as
  platform back, so `NavBackInterceptor` and sheets see it first. Off in two panes, over a dialog or
  sheet, at a tab root; per host `swipeBack = false`, per screen `DisableSwipeBack()`. The rules are
  unit-tested without Compose (`SwipeBackTracker`, `swipeBackArmed`) and driven by touch injection in
  the UI tests (jvm and the iOS simulator).
- **iOS edge swipe:** Compose Multiplatform 1.12.2's iOS host feeds its own edge-pan recognizer
  (`UIKitBackGestureRecognizer` / `CMPScreenEdgePanGestureRecognizer`) into a `UIKitNavigationEventInput`
  of the same dispatcher (seen in the `ui-uikit` klib symbols), so it ends in the handlers the UI
  tests exercise through `DirectNavigationEventInput`. Not proven here: the recognizer itself firing
  on a device, and how it shares a touch with the in-app swipe (both end in one back; a double back
  is not expected because UIKit cancels the touches it recognizes, unverified). That needs an
  XCUITest in an app.
- **Window-level overlays** (a full-screen media viewer over both panes and the chrome) are not this
  module's: `StapelOverlayHost` / `StapelOverlay` live in stapel-ui (same rank, the viewer's module) and
  the shell installs the host at its root, passing `swipeBack = false` here while one is up. A bare
  `StapelNavHost` has no host: such content is drawn in place, inside the screen.
- **A screen's navigator** (`ScreenScope.navigator`, `LocalNavigator` inside an entry) is the app's bound
  to that entry (`StapelNavigator.boundTo`): a push from the detail pane stacks there, and a change of the
  stack asked by a screen no longer in front is dropped (stapel-navigation, "Who asks"); `navigator.isInFront`
  says whether it is, `navigator.unbound` asks as no screen. An embed in a page slot (`ScreenScope.PageSlot`) is part of that screen and gets the same bound
  navigator. An embed in a chrome slot (`EmbedSlot`: app bar, drawer, rail) has no hosting screen and gets
  the app's, as do the shell's toolbar arrow, platform back, the back gesture and browser history.
- **Replace:** `Navigator.replace(route, twoPane = LocalPaneLayout.current.twoPane)` opens a new entry in
  one reduction (stapel-navigation's `NavCommand.Replace`): the detail pane's stack in two panes, the top
  on a phone. A list replacing what is open beside it calls it only in two panes (on a phone the list is
  the top).
- **Flows:** `Navigator.finishFlow(WithResult)` drops every entry of the flow; the shared owner is
  cleared once, when the last entry of the flow leaves every stack (UI test counts the clears).
- **Do not:** add Material here (the shell skins); depend on another brick from a contribution;
  collect `ExternalUris` elsewhere when `deepLinks` is given (one collector).
- **Browser history (web):** `StapelNavHost(webHistory = WebHistory())` (or `ShellConfig(webHistory = …)`)
  makes the page's address and back / forward follow the navigator; off by default (the page's history
  belongs to the app's one host, never a nested or test host), ignored off the web. `WebHistory.Mode.Hash`
  (default: `index.html#/path`, works on any static hosting) or `Mode.Path` with a `basePath` (needs a
  server that answers every app path with the page). The address is the top screen's path from the web
  route plan (as in deep links) or, behind a sign-in wall, the screen kept for after sign-in, so a reload
  there asks again and lands on it. Every push is one browser entry (`history.state.stapelIndex`); an in-app
  back moves the browser back (`history.go`); browser back is the app's back through the navigationevent
  channel (a `NavBackInterceptor` or sheet that takes it puts the browser forward again); back at the root
  leaves the app; forward reopens the screen that was left, rebuilding a detail chain of two panes (and a
  duplicate as one); a typed address opens its screen over the current one, the address of the screen shown
  only returning to its entry; a cold start or reload opens the address's stack (ancestors first, one entry each on a
  fresh load) and, after a reload, back to an older entry opens that entry's address. The rules are the
  pure `HistorySync` (common tests over a fake history that behaves like the browser's, including the
  asynchronous `popstate` of `history.go`); `BrowserHistoryTest` runs it on the real `window.history` in
  Chrome (push, back, forward, in-app back, deep-hash cold start, path mode); the showcase's `webSmoke`
  walks the real app (typed address, back, forward, reload, back past the reload, back out to
  `about:blank`). Not proven: tab switches and finished flows rewrite the current entry, so browser back
  does not replay them; Firefox and Safari.

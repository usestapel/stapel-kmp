# stapel-navigation — module map

- **Provides:** route/manifest types (`Route`, `DestinationSpec`, `EmbedSpec`, `NavManifest`,
  `toJson`), `resolveNav` → `ResolvedNav` (paths, container roots, dropped-with-reason, menus, tabs,
  synthetic stacks), `NavState` + `NavStateCodec`, `reduceNav` / `initialNavState`, `DefaultRouteGuard`,
  `DeepLinkResolver`, `ExternalUris`, `Navigator` / `StapelNavigator`, `ResultKey`,
  `NavCommand.FinishFlow` / `Navigator.finishFlow(WithResult)`, `NavCommand.Replace` /
  `Navigator.replace`, `ResolvedNav.tabHome`, `DestinationSpec.aliases`,
  `MOBILE_ONLY_ENTRY_FIELDS`, the two-pane split (`PaneLayout`, `paneLayout`, `NavState.panes`,
  `PaneMetrics`).
- **Seams:** `NavAuthSource` (the app adapts its session; navigation knows no auth library),
  `RouteGuard` (replace the default matrix), `NavPolicy` (the app names its sign-in and home
  destinations), `NavOverrides` (project overrides by id), `Navigator` (tests record calls).
- **Icons:** a destination's icon is a key (`NavIcon`), never a vector: the manifest and the web
  registry carry the key. `NavIcons.all` is the shared vocabulary every library draws from; an app adds
  its own keys with `NavOverrides(icons = setOf(NavIcon("bolt")))` (`stapelApp { navigation(overrides
  = …) }`) and draws them through its theme's icon set (`StapelTheme(icons = AppIcons.orElse(StapelIcons))`,
  a `StapelIconSet` resolving `"bolt"`). Any other key is still a `NavContractException` naming the
  seam (`ResolveTest`, `StapelAppTest`). A key with no glyph in the theme draws the `unknown` glyph.
- **Invariants:** `reduceNav` is pure (uids come from `NavState.nextUid`, never reused after a reset);
  a guard never says "no" for "unresolved" (`Wait`); a refused target is kept in `pendingReturn` and
  replayed after sign-in with its arguments; an orphan is dropped with a reason, never silently;
  contract errors throw `NavContractException`; paths equal the web route plan (held by the shared
  fixtures under `src/commonTest/resources/route_plan`, produced by stapel-tools).
- **Public start** (`NavPolicy.publicStart`, off by default): an anonymous user, at start and after
  sign-out, gets the tab host on `home` (or the first tab open to them) with only the public destinations
  that need no session; with neither such a tab nor such a home it is sign-in, as without it. The guard is
  unchanged: a protected target pushes sign-in (or the wall) and opens after it. Signing in without a
  target keeps the screens the anonymous user was on (`PublicStartTest`).
- **Sign-in leaves every stack on sign-in**, tab stacks included (sign-in opened with `navigate` from
  inside a tab); a tab left empty starts again from its root.
- **Drilled routes pair with their destination's default route.** `syntheticStack(route)` — the stack of
  every "go there" entry: links (`DeepLinkResolver`, `Navigator.open`), `ReplaceAll`, the target kept
  for after sign-in — is the ancestors, then the destination's default route when `route` is not it and
  the destination is a tab or lives under one (`tabHome`: a menu-visible top screen that opens without
  parameters, for any audience), then `route`. A link to a thread (`?c=<id>` of a tab destination)
  opens `[list, thread]` in that tab with the tab selected: back leads to the list, two panes put the
  thread beside it. A push (`navigate`) stays "open from here": it drills on the current stack, like
  any child destination (`DrilledRouteTest`). `Navigator.open` of a link whose screen is already on top
  changes nothing (a second tap on the same push link, an address that does not follow the screen).
- **A screen is not opened twice.** `Push` of the route already on top (route equality: type and
  arguments, so routes are data classes or objects) changes nothing: a double tap opens one screen. A screen
  that needs the same route twice passes `navigate(route, duplicate = true)`. Links (`OpenStack`),
  `ReplaceAll`, `Replace`, sign-in replay and a restored state are unaffected.
- **Who asks.** `Push.from` is the entry of the screen that asks; `StapelNavigator.boundTo(uid)` is the
  navigator that fills it in, and a host gives each screen its own. What such a navigator is told is dropped,
  without running the guard, once that entry is no longer in front: not the top of the stack, or in two panes
  not the top of its pane; under a cover, dialog or sheet neither pane is. So two fast taps on two rows open
  one screen (in two panes the second row is selected: the list is still the top of its pane), two fast
  `back()` calls from the screen on top close one screen, and a request made by a coroutine that finishes after
  its screen was left does nothing. Not so for a list-pane screen with a detail open in two panes: its first
  `back()` closes the detail beside it, the list is still in front, and a second fast call is applied too,
  closing the list when there is a screen under it.
  - What a screen's navigator does with each member:

    | `Navigator` member | `NavCommand` | Asked by a screen no longer in front |
    |---|---|---|
    | `navigate`, `tryNavigate` | `Push` (carries `from`) | dropped |
    | `replace` | `Replace` | dropped: it would replace the next screen |
    | `replaceAll` | `ReplaceAll` | dropped: it would close the next screen |
    | `selectTab` | `SelectTab` | dropped: it closes what is above the tab host |
    | `open` | `OpenStack` | applied: a link (a tapped push) names where to go from anywhere; it closes a dialog or sheet on top |
    | `back`, `backTo` | `Back`, `BackTo` | dropped, false |
    | `backWithResult` | `Back` | dropped, nothing delivered |
    | `finishFlow()`, `finishFlowWithResult(key, value)` | `FinishFlow` | finishes that screen's own flow while the screen is on any stack, also under another screen; dropped once it has left every stack |
    | `finishFlow(flow)`, `finishFlowWithResult(key, value, flow)` | `FinishFlow` | applied: the name says what closes |
    | `state`, `results`, `isInFront`, `unbound`, `linkTarget`, `lastRefusal` | none | change nothing |
    | `dispatch` | any | applied as given; only `Push.from` is checked |
    | none | `AuthChanged`, `StartOver` | the session's and the app's, never a screen's: sign-in, its return to the kept target and sign-out are never dropped |

  - In two panes `replace` from the list pane beside an open detail always acts as with `twoPane = true`: the
    detail pane's stack goes, whatever `route` is (a push keeps the detail under a cover, dialog, sheet or
    another list screen; `replace` does not). From the detail's top screen it replaces the detail as asked, from
    a detail screen under another one it is dropped.
  - An answer that has to land although something may cover its screen (a dialog, a sheet) is kept until
    `navigator.isInFront`, read again as `navigator.state` changes; it goes away with the screen.
  - A push tapped at a cold start: hand its link to `StapelApp.openUrl` or `navigator.open`, never to a screen's
    `navigate` or `replaceAll`. The link waits for the session (and for sign-in), and a dialog or sheet asked for
    while it waits opens over it, not instead of it (`NavigatorOriginTest`, `StapelAppTest`).
  - A callback that runs after sign-in or after a workspace switch asks through `navigator.unbound`: by then
    `AuthChanged` has removed the sign-in screen's entry, and `StartOver` has given every tab a new one.
  - A screen acts regardless with `navigator.unbound`: `navigator.unbound.navigate(route)`,
    `navigator.unbound.back()`. It lands as a request with no origin (in two panes a push replaces the
    detail). It works from a `ScreenScope` without a cast, and on a test's own `Navigator` it is that
    navigator.
  - Never dropped: a named flow, `open`, and anything with no origin (shell, toolbar arrow, drawer, platform back, the back gesture,
    web history, links, `dispatch`).
  - To know: `tryNavigate` returns false for a dropped or refused push; `back`, `backTo`, `finishFlow*`
    return false; `dispatch` returns `NavReduction.dropped`. A false `back` has two reasons, and `isInFront`
    tells them apart: `if (!navigator.back() && navigator.isInFront) closeApp()` (`NavigatorOriginTest`) closes
    only when there is nothing to pop. A drop leaves `lastRefusal` as it was and is
    one `stapel.navigation` line in the navigator's `StapelLogger` (the route's type, no arguments).
- **Replace** (`NavCommand.Replace(route, twoPane)`, `Navigator.replace`): a NEW entry (new uid: fresh
  saved state and presenter owner) in one reduction — `Push(singleTop)` keeps the entry instead. On a
  phone the top entry is replaced (a tab root never is: the route is pushed above it); in two panes
  the detail pane's whole stack becomes `[route]` (pushed into an empty detail), so back returns to the
  list; under a cover/dialog/sheet it acts as on a phone. A tab's default route switches tab; guarded
  like `Push`.
- **Start over** (`NavCommand.StartOver`): every tab back to a new root entry and everything above closed, in
  one reduction; the shown tab stays shown and `pendingReturn` is kept. For a change of what all screens show.
- **Flows.** `FinishFlow` removes every entry of a `FlowId` from every stack (plus what was opened
  above its lowest visible entry), keeps `pendingReturn` (completion, unlike `Back` out of the last
  sign-in step, which abandons it), and refills an emptied shown stack with its default route — the
  tab root, else home / the first other tab when the tab root belongs to the flow, else the start
  state. The sign-in destination's flow counts as sign-in: every step of it leaves on sign-in.
  Results go through `finishFlowWithResult`, delivered only when the flow was on a stack.
- **Aliases.** Extra absolute patterns per destination, matched by `DeepLinkResolver` after more
  literal patterns and after a canonical path of equal weight, opened through the same guard.
  `addressOf` / `uriFor` / the manifest's `route.path` stay canonical; `aliases` is a mobile-only
  manifest field. Two aliases, or an alias and a routed path, matching the same links are a
  `NavContractException` naming both owners (artifacts).
- **Children of an absolute-path top get no route.** A destination whose parent's path is absolute
  (`"/login"`) is dropped with the reason "parent '<id>' has an absolute path; children of an
  absolute-path entry get no route". This is deliberate parity with the web: the scaffold's route
  plan (stapel-tools `build_nav_route_plan`) mounts an absolute top as its own sibling route and
  never nests its children, so the web app has no URL for them either; the web skips them
  silently, here the drop is listed in `ResolvedNav.dropped`. Give such a screen its own absolute
  path, or hang it from a relative-path parent, to route it on both platforms.
- **Embeds whose target is missing.** An embed whose `opens` destination is not installed stays in
  its slot with `opens = null` (listed in `dropped` as `<id>#opens`): an app with auth alone keeps
  the account menu and its sign-out, without the "Account" action. Same as the web: the planner
  never drops an embed for its `opens`, and `AccountMenu` there offers sign-out only without
  `onOpen`. An embed is dropped only for a web-only slot or a missing `scope`.
- **Path join.** A child's path joins its parent's with exactly one slash (`"/c/:id"` under
  `"/gallery"` is `/gallery/c/:id`; under a start page with the empty path `""` it is `/c/:id`).
  The planner concatenates with `/`, which gives `//` for those two shapes; no registry entry
  uses them, so the shared fixtures are unaffected.
- **Two panes (list-detail).** `NavState.panes(nav, twoPane)` is a pure, stateless image of the one
  stack: the selected tab's root plus the `PaneRole.List` destinations directly above it form the
  list pane; what was drilled into from there (up to the first non-`Screen` entry) is the detail
  pane's own stack; a cover, dialog or sheet and everything above it is drawn over both. The same
  state gives the same split at every width, so crossing the breakpoint is not a state change: no
  migration, no debounce, nothing to thrash. Back needs no command of its own — popping the top
  pops the detail stack, then clears the detail, then acts on the list. `PaneLayout.showsBack`:
  in two panes a detail screen shows back only when the detail stack is deeper than one (with the
  detail empty, the list's own depth decides); on a phone every screen above the first does. A push from
  the list pane, or from nobody (`from` null), replaces the detail; a push from the detail's top screen
  stacks in it, and back returns to the previous detail. Narrowed to one pane that is the list, then the
  detail chain in order.
  `PaneLayout.selected` is the detail root (the row the list highlights), null on a phone. Without
  a tab host only leading `PaneRole.List` entries form a list (the sign-in screen is never split).
  Switching tabs swaps the detail with that tab's own drilled stack (drilled screens live on the
  tab's stack); re-selecting the tab clears it.
- **Pane widths** (`PaneMetrics`): whether there are two panes is the token breakpoint's call
  (`WidthClass.Tablet` up, tablet = 768 dp, the web's). The list pane is 350 dp, 450 dp in a window
  wider than 1100 dp; the detail takes the rest. These are layout constants kept in this one place
  until the token source declares a list-pane width (the proper home, shared with the web); do not
  add a Kotlin-only token for them.
- **Do not:** add Compose, lifecycle or Koin here (dependency-direction gate); depend on another brick
  — name foreign parents by id string; mutate `NavState` outside `reduceNav`; collect
  `ExternalUris.incoming` or a result flow from two places.

# stapel-navigation — module map

- **Provides:** route/manifest types (`Route`, `DestinationSpec`, `EmbedSpec`, `NavManifest`,
  `toJson`), `resolveNav` → `ResolvedNav` (paths, container roots, dropped-with-reason, menus, tabs,
  synthetic stacks), `NavState` + `NavStateCodec`, `reduceNav` / `initialNavState`, `DefaultRouteGuard`,
  `DeepLinkResolver`, `ExternalUris`, `Navigator` / `StapelNavigator`, `ResultKey`,
  `NavCommand.FinishFlow` / `Navigator.finishFlow(WithResult)`, `DestinationSpec.aliases`,
  `MOBILE_ONLY_ENTRY_FIELDS`, the two-pane split (`PaneLayout`, `paneLayout`, `NavState.panes`,
  `PaneMetrics`).
- **Seams:** `NavAuthSource` (the app adapts its session; navigation knows no auth library),
  `RouteGuard` (replace the default matrix), `NavPolicy` (the app names its sign-in and home
  destinations), `NavOverrides` (project overrides by id), `Navigator` (tests record calls).
- **Invariants:** `reduceNav` is pure (uids come from `NavState.nextUid`, never reused after a reset);
  a guard never says "no" for "unresolved" (`Wait`); a refused target is kept in `pendingReturn` and
  replayed after sign-in with its arguments; an orphan is dropped with a reason, never silently;
  contract errors throw `NavContractException`; paths equal the web route plan (held by the shared
  fixtures under `src/commonTest/resources/route_plan`, produced by stapel-tools).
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
  detail empty, the list's own depth decides); on a phone every screen above the first does.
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

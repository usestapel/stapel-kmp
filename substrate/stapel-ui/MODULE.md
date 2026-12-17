# stapel-ui — seams and invariants

- **No Material here, ever** (R9, `checkDependencyDirection`): Material 3 lives in `stapel-ui-material3`.
  A brick UI library sees only this module, so it cannot bypass the skin.
- **Skin seam:** `StapelSkin` has twenty-six slots (`StapelSkinSlots`). The first twelve (Button … Snackbar, what the auth
  screens need) are abstract; the later ones (Toggle, Tabs, Chip, Avatar, Badge, NavigationBar,
  NavigationRail, PullToRefresh, and every slot added since) default to `FoundationSkin`, so a new
  slot never breaks a skin. Slot duties are KDoc on each spec and are tested by the skin contract
  (`showcase/skin-contract`: `assertSkinContract(skin)`, `assertTopBarSurvivesLargeText`,
  `assertSlotsSurviveLargeText`), which every skin must pass; each duty has an inversion test (a skin
  breaking it is caught) in `FoundationSkinTest`.
- **Focus ring is keyboard-only:** `stapelFocusRing` (and a link's focused colour) show focus only while the
  window's last input was a navigation key, as the web `:focus-visible` rule does. The outermost `StapelTheme`
  tracks it in `LocalStapelInputModality` (pointer press vs Tab/arrows/D-pad/Enter/Space) because Compose's own
  input mode stays on the keyboard mode on desktop and web. A skin draws a focus indication only through
  `stapelFocusRing`; a text input uses the internal always-on variant.
  The ring is two bands inside the edge (`focus-ring`, then `surface`), so it shows on a control filled with the ring's own
  colour (a brand button) in light and dark (`FocusRingModalityTest`).
- **Analytics seam** (`Analytics.kt`, `skin/TrackingSkin.kt`): interactive specs carry `event: Tracking`
  (a catalogue's `StapelEvent`, `.with(props)`, `.at(key)`, a `Mark`, `FlowStep(flowId, mark)`,
  `Untracked(mark, reason)`). `StapelTheme` wraps whatever skin it is given in `TrackingSkin`, which arms
  each spec (nested ones too: dialog and banner actions, top-bar buttons and avatar, a field's trailing
  action, menu items, chip-group chips, the navigation action, a row's avatar) so its handler records
  through `LocalStapelAnalytics` first, then runs; the armed copy carries `SkinDrawn`, so a wrapper that
  hands the spec on never records twice. Value props come from the interaction: `checked`, `index` (tabs,
  pager), `value` (stepper), `destination` (navigation), and every record carries `kind`. A
  `TextFieldSpec` records one `edit` when focus leaves the changed field (never the text). Skins stay
  unaware: a skin never records. `tracked(…)` wraps a raw handler, `rememberTrack()` records a
  whole-surface gesture. `LocalStapelAnalytics` is `Analytics.Noop` until `stapel-app` provides the bound
  one. `StapelUiEvents` is this module's catalogue (the media viewer's zoom, paging and dismissal).
  `TrackingSkinTest` fails when a slot is added to the contract and not armed.
- **Test tags** (`TestTags.kt`): one identity per element; the tag is derived, never a second string.
  `TrackingSkin` fills each spec's `testTag` with `event.id` when the caller gave none and tags are on (an
  explicit `testTag` is an override kept for existing callers). Every tag this module, the skins, the bricks
  and the showcase write goes through the internal `Modifier.stapelTag(id)`, whose public doors are
  `Modifier.stapelTestTag(tag)` / `stapelTestTag(tag, key)` (a non-interaction element: a screen root, a
  list; the keyed form writes `<tag>#<key>`, `stapelTagOf`, computed only while tags are on) and
  `Modifier.optionalTestTag` (skins). All return the receiver unless `LocalStapelTestTags` (static, default
  **false**) is on. A raw `testTag(` in any main source set fails `checkSourceRules` (G-U1). A key is 1–64
  characters of `[A-Za-z0-9_-]`, never a person's data: an opaque, high-entropy personal id (a session token
  id, a UUID) goes through `stapel.runtime.stableKey` (an unsalted 64-bit FNV-1a hash, 16 hex characters);
  a phone number, an e-mail or a small or sequential id is never hashed into a tag (it can be brute-forced
  back; `stableKey` reports it); a malformed key is reported
  (`stapel.canon`) and replaced by its stable key. `stapel-app` turns tags on from `StapelEnvironment.testTags`
  (off unless the environment sets it); tests through `stapel-ui-testing`. Android dialogs, popups and
  sheets are windows of their own: `Modifier.testTagsWindowRoot()` (applied by the foundation and Material
  skins' dialog and menu hosts and by `stapel-app`'s root) sets `testTagsAsResourceId` there while tags are
  on (`WindowRootTest`, Android host). Measured cost with tags off (`TagCostTest`, JDK 21): `stapelTag`
  504 B over 200 000 calls (0.003 B/call; on: 48 B/call, the tag element); `armed()` of a spec whose event
  records nothing 0 B (passed through, no tag derived); a spec whose event records is copied with its
  wrapped handler (80 B/call for a `ButtonSpec`). `TagCanonTest` proves zero tagged nodes over every slot
  with the flag off, and every spec's id as its tag with it on.
- **Raw interaction seam** (`interaction/`): `Modifier.interaction(event, enabled, role,
  interactionSource, indication, onLongClick, onDoubleClick, onClick)` (tap and keyboard activation `click`,
  long press `long_press`, double tap `click` — the web's table), `interactionToggle(event, value, …)`,
  `interactionDrag(event, state, orientation, …, accessibilityActionLabel, onAccessibilityAction, onCancel,
  onCommit)` (one record at the release; a cancelled drag records nothing and runs `onCancel`; a discrete
  equivalent becomes a custom accessibility action that records `drag`), `interactionScroll(event, state)`
  (observes only; records `depth` and `reached_end` when the position settled 150 ms and a deeper bucket —
  25/50/75/100 % of a `ScrollState`, first visible item 10/25/50/100/250 of a lazy list or grid, or the end —
  was reached since it appeared, only after the person scrolled: a drag past the touch slop or the state's
  `DragInteraction.Start`, a wheel or trackpad `PointerEventType.Scroll`, a scrolling key; a programmatic
  scroll or content changing under the offset moves the baseline instead; at most five per appearance; the
  web's rules, `ScrollSamplerTest` runs the shared `sampling-vectors.json`), `interactionTag(tracking)` (tag
  only). `event` has no default. These are the only callers of `clickable` / `combinedClickable` /
  `toggleable` / `draggable` outside the skins (lint, not yet a gate).
- **Floating chrome over the status bar:** a `SkinChrome` whose top bar floats draws
  `StatusBarScrim(statusBar)` under the bar (`StapelPage` and the shell call it with the top inset): the
  `surface` colour behind the status bar, fading out over `StatusBarFade` below it, so the status bar
  stays legible over content scrolled under it. Docked chrome never calls it; zero inset draws nothing.
- **Variants are data:** one spec per slot; a variant is an enum or a field (`AvatarSize`,
  `BadgeEmphasis`, `ListItemMedia`, `ListItemAccessory`, `ChipKind.Input`), never another function. Specs
  carry data — strings, enums, `StapelIcon`, other specs — never a design-system handle (no Material
  type, no `Color`, no scroll behaviour). `ListItemSpec.leading`/`trailing` lambdas remain as an escape
  hatch; prefer `media` / `value` / `accessory`.
- **Rules shared by skins** live once in `skin/SlotSupport.kt` (badge cap and visibility, avatar name and
  initials, `stapelToggle` interaction, `refreshAction`, the list value-block width) and
  `ComponentColors` (badge / chip / avatar colours derived from the roles), so two skins cannot drift.
- **Images:** `stapel-ui` loads nothing. `LocalStapelImages` (`StapelImages`) turns a source string into
  a painter and an `ImageRequest` (`stapel-image`) into a `StapelImageState` (Loading / Ready / Failed);
  while it is not ready every slot draws its fallback (the avatar ladder: image → initials → glyph →
  person glyph). The default, `NoStapelImages`, loads nothing (`ImageError.NoLoader`): an app without
  `stapel-image-compose` still renders every slot. `StapelAsyncImage(image: StapelImage, …)` measures
  its slot, picks the ladder variant (upgrade-only), draws the inline preview while loading (blurred for
  a photo, sharp for a poster, whole for a waveform) and an error arm on failure; `StapelAvatar(name,
  image: StapelImage?)` hands the avatar-sized variant to the Avatar slot. No Coil type is on this
  classpath (the loader is the app's, provided once).
- **Media viewer** (`StapelMediaViewer`, `MediaViewer.kt`; a composite, no slot of its own): a foundation
  `HorizontalPager` over `StapelImage`s from an index (mirrored right to left); every picture goes through
  `StapelAsyncImage` at the screen's size, contained, so the inline preview stands until the ladder variant
  fitting the screen loads (upgrade-only; the original only when the ladder has nothing that size); the
  pages beside the current one are composed, so they load before they are swiped to. Gestures (the
  numbers and pure rules are `MediaViewerRules`, each a test): pinch 1×–5× with pan clamped to the edges,
  the pager does not page while the picture is zoomed (scroll disabled and the zoomed pan consumed);
  a double tap zooms to 2.5× keeping the tapped point under the finger, the next one resets; at 1× a
  vertical drag either way dismisses past 120 dp or on a fling ≥ 900 dp/s in the drag's own direction,
  the backdrop fading to `1 − 0.85·p` and the picture to `1 − 0.6·p`, else it springs back (snaps under
  reduce motion; so does the double-tap zoom). Chrome: a round back button through the skin's
  `IconButton` at the top start on `surface-raised` at 80 % (inside the safe-drawing insets) and the
  position chip ("2 / 3", isolated left to right) at the top end; the backdrop is the darker of `text` /
  `surface`. Platform back closes it first (through `StapelOverlay`, only where a dispatcher owner exists);
  the position is the viewer's state description and a polite live region; a close custom action; each
  picture carries its name from `names`. It is a `StapelOverlay`: under a window host (the shell) it
  covers the whole window — both panes and the app's bars; without one it fills its parent in place.
- **System bars** (`SystemBars.kt`, `StapelSystemBars(darkBackground)`): the outermost `StapelTheme`
  sets the status- and navigation-bar icon contrast from its mode (light icons on a dark theme); a screen
  that draws its own backdrop (the media viewer, from the backdrop's luminance) registers a request while
  composed, and the newest request wins until it leaves. Android sets the window's appearance (API 30+
  `WindowInsetsController`, the light-bar flags below); iOS and desktop do nothing yet (`SystemBarsTest`).
- **Window-level overlays** (`Overlay.kt`): `StapelOverlay(onBack) { … }` puts full-window content above
  everything a `StapelOverlayHost` draws while the caller is composed (with the caller's composition
  locals), and removes it when the caller leaves; platform back reaches the topmost overlay's `onBack`
  first (the host registers at the navigation event dispatcher's overlay priority); without a host it
  draws in place (a bare screen, a test, a story — never nothing). The app shell installs the host at
  the window's root and turns its swipe back off while one is up. `StapelMediaViewer` is one.
- **Every interaction names its event** (`Specs.kt`, `Analytics.kt`). The rule per spec, by whether the
  spec can be static: `ButtonSpec`, `IconButtonSpec`, `ToggleSpec`, `TabsSpec`, `SelectSpec`,
  `MenuItemSpec`, `StepperSpec`, `NavigationSpec`, `PullToRefreshSpec` are always interactive, so
  `event: Tracking` is a required constructor parameter (a declared event, `FlowStep(...)`,
  `Untracked("reason")`). `SurfaceSpec`, `ListItemSpec`, `ChipSpec`, `AvatarSpec`, `SnackbarSpec`,
  `PagerIndicatorSpec`, `ListStatusSpec` are mostly static: the primary constructor takes the nullable
  handler and a required `event`, and a secondary static constructor (no handler, no event) is the
  decoration; the `Stapel*` wrappers have the same two overloads. A handler already wrapped by
  `tracked(...)` takes `event = HandlerRecords`; a spec a skin builds itself takes `SkinDrawn`
  (`TrackingSkin` arms a handler only when the event is a recordable one). Optional actions travel as
  `TrackedAction(onAction, event)` (`ErrorState(retry = ...)`, `LoadBoundary`, `LoadList(refresh = ...)`).
  The compiler holds this where the lint rule (named handlers only) cannot see a positional one.
- **Top bar avatar:** `TopBarSpec.avatar` (an `AvatarSpec`; `StapelPage(avatar = …)`) sits between the
  navigation and the title, at the spec's size, mirrored in right to left (contract duty `TopBar.avatar`).
- **Picture picker seam** (`StapelImagePicker`, `LocalStapelImagePicker`, `PickedImage`): placed here next
  to `LocalStapelImages` because platform pickers need the composition (an Android activity-result
  launcher is registered while composed). `rememberLauncher(max, onPicked)` answers `PickedImage`s:
  `stapel-image`'s `ImageSource` (what an upload queue takes, unchanged), a `preview` source the image
  loader draws at once (`file://`, `content://`) and the size when known; `fromClipboard()` is the
  desktop paste hook (empty by default). The default, `StapelImagePicker.None`, is `available = false`:
  a caller shows no attach control at all, never a button that does nothing. `arrivals` (a flow of
  `ArrivedImages(pictures, via = Dropped | Pasted)`, empty by default) carries pictures that arrive
  without the launcher; a screen that takes pictures collects it while shown. On Android, iOS and desktop
  the app provides the picker (Android Photo Picker, `PHPickerViewController`, a desktop file dialog);
  in the browser `BrowserImagePicker` (wasmJs) is the implementation: the launcher is a hidden
  `<input type="file" accept multiple>` (no permission, `cancel` answers an empty list, no `capture`:
  the seam has no camera entry), `arrivals` listens to the page's `paste` and file `drop` while collected
  and takes only events that carry accepted files, bytes are read at pick time and the preview is a
  `blob:` URL (stapel-image-compose reads it). `BrowserImagePickerTest` drives it with synthetic
  `File`s: the native dialog cannot be opened headless, so the test hands the input its files and
  dispatches `change` / `cancel` as the dialog would. For upload the app adds the codec
  (`stapel-image-codec`) and the uploader.
- **Wrappers carry defaults**, skin methods take none. Every slot has a wrapper (`StapelToggle`,
  `StapelChip`, `StapelAvatar`, `StapelBadge`, `StapelPullToRefresh`, `StapelNavigationBar`,
  `StapelNavigationRail`, …). Bricks call `StapelButton(…)`, never `StapelTheme.skin.Button(…)`.
- **Copy comes from the caller** for anything not in the `stapel.ui.*` floor bundle. The wrappers
  default the generic labels to the floor (`stapel.ui.close`, `cancel`, `confirm`, `clear`, `done`,
  `no_matches`, `refresh`, `remove`; `search` is there for callers): `StapelDialog`, `PickerSheet`,
  `StapelSelect` / `StapelMultiSelect`, `ConfirmDialog`, `StapelPullToRefresh`, a search field's clear
  action and an input chip's remove action. The floor's `Dismiss` is the fallback only where a slot
  must name a control.
- **Screen titles, once:** a screen names itself with `StapelScreenTitle(text)`, never a heading of its
  own. When a chrome with a title hosts it (`LocalStapelChromeTitle`: the app shell's top bar, a
  `StapelPage` drawing its bar from `title`) the chrome shows the text and the screen draws nothing;
  hosted bare, the screen draws it as its heading. A screen may publish a subtitle and an avatar with
  the title (`StapelScreenTitle(text, subtitle = …, avatar = …)`, `ChromeTitleSpec`); the chrome's bar
  draws them, a bare heading draws the text only. A `StapelPage(title = …)` hosted under the shell's
  titled bar hands its title to that bar and draws no bar of its own (its actions stay as a row,
  `STAPEL_PAGE_ACTIONS_TAG`; back is the shell's). Dialogs and sheets title themselves through `title`.
- **Gutter:** `StapelPage` applies `StapelTheme.layout.pageGutter` (4 / 8 / 24 dp) once. A screen
  never adds its own horizontal root padding.
- **Size classes** come from the token breakpoints and the window width (`LocalWindowInfo`), not
  from Material's adaptive classes.
- **Responsive type and spacing (seam only):** `responsiveScales` reads `responsive.extra` roles
  `type.<step>`, `type.<step>.line` and `space.<n>` when the tokens carry them and picks the size class's
  value; absent roles keep the single scale. The token source (shared with the web) does not emit them
  yet — no Kotlin-only token is ever added here.
- **Input:** `Touch` on Android and iOS, `Pointer` on desktop (platform source sets exist only for
  this and the touch floor: 48 dp Android, 44 pt iOS).
- **Colours** only from `StapelTheme.colors`; no colour literal in a brick.
- **Strings:** `stapelString` / `stapelPlural` recompose on a locale switch; error text goes through
  `LocalStapelErrorText` (stapel-result's `ErrorTextResolver`).
- **Icons** are neutral ids (`StapelIconIds`); the default glyphs are vector drawables bundled as
  Compose Multiplatform resources (`src/commonMain/composeResources/drawable/stapel_icon_<id>.xml`,
  internal `Res`), the standard carrier for drawables and fonts; strings stay on our own engine
  (`stapel-i18n`). `StapelIconSet.resolve` is composable so a set can load from resources. Proven by a
  consumer build against the staged artifact (jvm and iOS simulator draw the glyph; the Android AAR
  carries `assets/composeResources/…`). An unknown id draws a square. One style: 24-unit grid, stroke
  1.75, round caps and joins, square corners; the transport glyphs (`play`, `pause`) are solid. Modules
  use these ids instead of drawing their own (permissions-ui and image-editor do); `IconIdsTest` (jvm,
  reflection over `StapelIconIds`) fails when an id has no glyph or no bundled drawable. Story: `ui/icons`.
- **Select is a sheet, never a dropdown:** the `Select` slot draws the field; `PickerSheet` (single /
  multiple, search folding case and accents, a lazy list) is the picker; `StapelSelect` /
  `StapelMultiSelect` pair them.
- **`StapelPage` wires once** what every screen needs: insets (safe drawing, keyboard included — an
  `insets` parameter for tests and special hosts), the gutter, the top bar from `title` (with
  `largeTitle` collapsing on scroll via `TopBarSpec.collapsedFraction`), pull-to-refresh (`refresh`) and
  the snackbar host (`snackbars`) above the bottom bar.
- **Pull-to-refresh is one gesture for every skin** (`PullRefresh.kt`): `PullRefreshSlot` implements the
  whole slot (state, layout, accessibility action, named progress node, pointer control); a skin passes
  only its ring and its pointer control. The content slides down, the ring sits in the gap; 1:1 to
  1.4 × 72 dp, then the square root of the travel; the refresh starts at 72 dp under the finger; one
  clamped spring for every settle. Only a refresh started here (a pull, or the pointer control through
  `PullRefreshState.start`) opens the gap: a `refreshing` that began elsewhere stays quiet and is only a
  named progress node. A spinner never outlives its load (closes when `refreshing` drops; 1.5 s grace
  when no load was seen; one minute at most). Under reduce motion the ring does not turn.
- **A hiding top bar** (`CollapsingBar.kt`): `StapelPage(topBarBehavior = HideOnScroll)` lays the bar
  over the content and provides `LocalStapelCollapsingBar`; the content pushes the bar off 1:1 by what it
  actually scrolled, a fully hidden bar absorbs slow scroll back (`REVEAL_CREDIT`) but returns on a swipe
  or near the top, and an idle scroll snaps to the nearer edge by scrolling the content. The page's own
  scroll and `LoadList` join it; any other self-scrolling content uses `Modifier.stapelCollapsingBar` and
  pads its top by `stapelPageBarInset()`. The pull-to-refresh strip sits under the bar. Not combined
  with `largeTitle` or a page under an outer chrome title (the bar stays as it is there). A bar drawn
  from `title` fades its content on the way (`TopBarSpec.contentAlpha` = `CollapsingBarState.contentAlpha`,
  gone by 70 % of the travel); skins apply it to the bar's children only (`topBarContentAlpha`, no layer
  at 1), the background keeps sliding opaque (contract duty `TopBar.contentAlpha`).
- **Chrome seam** (`skin/Chrome.kt`): a host of chrome asks the skin for its `SkinChrome`
  (`StapelTheme.skin.extension(SkinChromeKey)`; `DockedChrome` by default). `floatingNavigation` makes the
  host lay the bar over the content and publish the room it covers as `LocalStapelBottomChromeInset`;
  `Host` lets the skin capture the content area its chrome floats over. `StapelPage` keeps that room
  clear inside its scroll (plain padding when it does not scroll; an edge-to-edge, non-scrolling page
  leaves it to its content) and `LoadList` adds it to its content padding.
- **Dialog parts are data:** `DialogSpec.icon` (`DialogIcon`: glyph, tone, decorative), `headerAlignment`
  (`Start` / `Center`), `actions` (`ButtonSpec`s, main first) laid out by `actionsLayout` (`End` row, main
  last / `Stacked` full width, main on top). The layout lives once in `skin/DialogParts.kt`
  (`DialogHeroHeader`, `DialogIconDisc`, `DialogActions`, `drawnActions`); a skin passes its title text
  and buttons. Unset, a dialog draws exactly as before (unchanged baselines). Contract duties
  `Dialog.icon`, `Dialog.headerAlignment`, `Dialog.actions`, each with inversion skins in `FoundationSkinTest`.
- **Menu is for actions, never values:** the `Menu` slot is an action menu at its anchor (overflow,
  row actions; `StapelOverflowMenu` is the "more" button with its own state); picking a value stays
  `Select` + `PickerSheet`. A tap runs the item and closes the menu; the pane has a dismiss action.
- **Stepper** (quantity) clamps through `stepperValue` (no overflow at `Int.MAX_VALUE`), disables the
  button at each bound, and takes its button names from the caller. **ChipGroup** draws every chip
  through `StapelTheme.skin.Chip`, so a project chip applies inside groups too; wrap or scroll.
- **Right to left:** `assertSlotsMirrorInRtl` (skin contract) holds every skin to mirrored placement
  (top bar, row value, banner dismiss, chip remove, tabs, navigation, pager, stepper, field actions);
  a code field's digit cells stay left to right; an `autoMirror` icon is mirrored whatever its set's
  vector says (`stapelIconVector`). RTL baselines are story states with `rtl = true, locale = "ar"`.
- **Paged lists:** `LoadList(state: PagingState, onLoadMore, onRetry, empty, onRefresh, key)` is the lazy
  paged list over `stapel-mvi`'s `PagingMachine` state (the eager `LoadList(Resource<List<T>>)` stays for
  short lists inside a scrolling page). Arms: first load (progress), first load failed (`ErrorState` +
  retry), empty only after a successful load, rows; the last row is the `ListStatus` slot (appending /
  append failed with retry / end), the first row says when held rows are stale or failed to refresh;
  the skin's `PullToRefresh` wraps it when `onRefresh` is given. `onLoadMore` fires when the last
  visible row is within `prefetchDistance` of the end and `PagingState.canLoadMore` holds (a short
  first page asks at once; an in-flight, failed or finished append never asks again by scrolling).
  `ListStatus` duties are in the contract (`ListStatus.width/appending/failed/end/stale`, each with an
  inversion skin in `FoundationSkinTest`); `LoadListTest` drives the composite with and without a real
  `PagingMachine`.
- **Composites** (no slot of their own, built from slots): `StatusPage` (three `StatusSize`s;
  `EmptyState` is its compact form), `SectionHeader` (five sizes, one `SectionHeaderAction`),
  `AdaptiveGrid` (`adaptiveColumns`, the `GridCells.Adaptive` rule), `PickerSheet`, `StapelMediaViewer`.
- **Reduce motion:** `LocalStapelReduceMotion` (from `StapelTheme(reduceMotion = …)`, the platform setting
  by default: Android animator scale 0, iOS Reduce Motion, desktop false). `shimmerBrush()` is a still fill
  under it; the contract proves both states by pixel capture.
- **Text transformations are the caller's:** `TextFieldSpec.inputTransformation` /
  `outputTransformation` and `CodeFieldSpec.inputTransformation` are forwarded, never invented by a skin;
  `TextFieldSpec.keyboardOptions()` lets a transformation's keyboard type win over the kind's. The code
  field's own filter keeps ASCII digits only and runs after the caller's transformation.
- **Layout direction follows the strings locale:** `StapelTheme` provides `LocalLayoutDirection` from the
  active locale of its `StapelStrings` (`layoutDirectionOf` over `stapel-i18n`'s `writingDirectionOf`), so
  `strings.setLocale("ar")` mirrors the UI with no other wiring; the app starts its strings in the
  platform locale (`stapelApp` does, from `LocaleProvider`, and follows its changes). A direction
  provided above the theme is ignored — except under a bare theme without app strings (the `en` library
  floor), which keeps the platform's direction. `StapelTheme(layoutDirection = …)` (also on `StapelMaterialTheme`) is the explicit override;
  nested themes that pass none inherit it. Proven by `LayoutDirectionTest`; the skin contract's RTL pass
  reaches RTL through an Arabic strings locale.
- Not yet here: `StapelSvg` (backend-sent SVG), Inter font artifact.

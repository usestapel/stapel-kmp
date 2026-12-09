---
level: minor
modules: [stapel-runtime, stapel-ui, stapel-ui-glass, stapel-ui-material3, stapel-app, stapel-shell, stapel-navigation-compose, stapel-image-editor, stapel-permissions-ui, stapel-auth-ui, stapel-profiles-ui]
---
UI analytics seam: every committed interaction is tracked, part of a declared flow, or opted out.

- `stapel-runtime`: `Tracking` (`StapelEvent`, `TrackedEvent`, `FlowStep`, `Untracked`), `EventCatalog`
  (a module's declared events, `registry` for `AnalyticsOptions.registry`) and `Analytics.track(Tracking)`.
- `stapel-ui`: `LocalStapelAnalytics` (no-op by default), `tracked(event[, props]) { }` (also the
  `(T) -> Unit` form with props from the argument), `rememberTrack()` for whole-surface gestures, and
  `event: Tracking? = null` on the interactive specs (`ButtonSpec`, `IconButtonSpec`, `SurfaceSpec`,
  `ListItemSpec`, `SnackbarSpec`, `ToggleSpec`, `TabsSpec`, `ChipSpec`, `AvatarSpec`, `SelectSpec`,
  `PagerIndicatorSpec`, `MenuItemSpec`, `StepperSpec`, `NavigationSpec`, `PullToRefreshSpec`,
  `ListStatusSpec`) and on the matching `Stapel*` wrappers. The theme arms the skin once: a spec's event is
  recorded before its handler, once (a button inside a tracked row records only itself), with the committed
  value (`checked`, `index`, `value`, `destination`); custom skins get it for free. `ConfirmDialog(event)`.
  `StapelAvatar(spec)`, `StapelNavigationBar(spec)`, `StapelNavigationRail(spec)` overloads.
  `SkinChrome.StatusBarScrim` and `StatusBarFade`: floating top chrome draws a page-coloured fade behind
  the status bar (`StapelPage` and the shell; docked chrome is unchanged). `STAPEL_STATUS_BAR_SCRIM_TAG`.
- `stapel-app`: `StapelAppContent` provides the bound `Analytics` as `LocalStapelAnalytics`.
- Catalogues: `StapelUiEvents` (media viewer), `ShellEvents` (tab, section, back by button or swipe,
  actions), `AuthUiEvents`, `ProfilesUiEvents`, `ImageEditorEvents`, `PermissionsUiEvents`.
- `stapel-navigation-compose`: `StapelNavHost(onSwipeBack)`.

Breaking: the spec classes gained a trailing constructor parameter (binary-incompatible for positional
calls from compiled code; source-compatible). `event` is optional for now and enforced by the
`StapelUntrackedInteraction` lint rule; once chat-ui has adopted the seam it becomes required on the
interactive specs (a source-breaking minor).

# stapel-permissions-ui — module map

## Provides
- `StapelPermissionsHost(permissions, icons)` — attaches itself as the controller's host while
  composed and draws `permissions.prompt`; `HoldPermissionPrompts(permissions, active)` — a transient
  message holds prompts back while `active`.
- `PermissionPromptDialog(scenario, step, onChoice, icons)` — the stateless prompt (stories, custom hosts).
- `PermissionsUiBundle` (`stapel.permissions.<kind|generic>.<ask|denied_soft|denied_destructive>.<title|rationale|primary|secondary>`, en + ru),
  `PermissionIcons` (glyphs for the predefined kinds, keyed by kind id), `PermissionPromptTags`.

## Rules
- The surface is the skin's Dialog slot (`StapelDialog`): sheet on a phone, modal otherwise; no surface
  of its own. Sheet: icon, title, rationale, then the main button and the other one stacked full width.
  Modal: the buttons in the footer row (other, main).
- Copy resolution per part: the scenario's key, then its kind's default key, then the generic key —
  each from the app's strings first, then this module's copy for the active language (unregistered,
  the prompt still shows real text, never a raw key).
- Icon resolution: the theme's icon set for the scenario's icon id, then `PermissionIcons`, then the
  generic shield glyph. The icon is decorative (`contentDescription = null`); the title is a heading
  and the pane's accessible name; buttons are named by their labels.
- The destructive step's "don't show again" is a text button (low emphasis), "open settings" the main one.
- Right to left and reduce motion follow the theme (nothing here animates; the slot's own motion is the skin's).

## Gaps in `stapel-ui` this module works around (reported, not edited)
- `DialogSpec` has no icon / hero area: the icon and the centred title are drawn in the content, the
  slot's own title is left empty (`accessibleName` names the pane), so the dismiss button sits alone in
  the slot's header row.
- The footer is a `Row` without `RowScope` and aligned to the end: full-width stacked buttons on a
  sheet are drawn in the content instead.
- The default icon set has no microphone, camera, picture, pin, people, calendar, Bluetooth, activity
  or target glyph: `PermissionIcons` draws them.

## Tests (`src/skikoTest`, desktop and the iOS simulator, foundation skin)
Each step rendered with its copy and icon, buttons wired (continue asks the system and grants; not now
and the dismiss action dismiss; open settings opens; don't show again sets never), the wide modal in
Russian, a scenario key overriding the kind's copy, a transient message holding the prompt until it
goes, right to left, every predefined kind has copy in both languages and a glyph.
Stories: `showcase/stories/permissions` (baselines under `snapshots/`).

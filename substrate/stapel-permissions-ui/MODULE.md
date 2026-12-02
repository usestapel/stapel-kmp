# stapel-permissions-ui — module map

## Provides
- `StapelPermissionsHost(permissions)` — attaches itself as the controller's host while
  composed and draws `permissions.prompt`; `HoldPermissionPrompts(permissions, active)` — a transient
  message holds prompts back while `active`.
- `PermissionPromptDialog(scenario, step, onChoice)` — the stateless prompt (stories, custom hosts).
- `PermissionsUiBundle` (`stapel.permissions.<kind|generic>.<ask|denied_soft|denied_destructive>.<title|rationale|primary|secondary>`, en + ru),
  `PermissionKindIcons` (the default-set icon id of each predefined kind, keyed by kind id), `PermissionPromptTags`.

## Rules
- The surface is the skin's Dialog slot (`StapelDialog`): sheet on a phone, modal otherwise; no surface
  of its own. Every part is the slot's: the icon is the hero (`DialogIcon`), the title is the dialog's
  title (centred, `DialogHeaderAlignment.Center`; the pane's name and the heading), the rationale is the
  content, the two buttons are the slot's `actions` (main first) — `Stacked` full width on a sheet,
  `End` in a modal (other, main).
- Copy resolution per part: the scenario's key, then its kind's default key, then the generic key —
  each from the app's strings first, then this module's copy for the active language (unregistered,
  the prompt still shows real text, never a raw key).
- Icon resolution: the scenario's icon id when the theme's icon set draws it, else the predefined kind's
  default-set id (`PermissionKindIcons`: microphone, camera, image, map-pin, users, calendar, bluetooth,
  activity, target, bell), else `shield-check`. The module draws no glyph. The icon is decorative; the
  title is a heading and the pane's accessible name; buttons are named by their labels.
- The destructive step's "don't show again" is a text button (low emphasis), "open settings" the main one.
- Right to left and reduce motion follow the theme (nothing here animates; the slot's own motion is the skin's).

## Tests (`src/skikoTest`, desktop and the iOS simulator, foundation skin)
Each step rendered with its copy and icon, the slot's parts (hero above the title, title as pane name and heading, stacked full-width actions with the main one on top), buttons wired (continue asks the system and grants; not now
and the dismiss action dismiss; open settings opens; don't show again sets never), the wide modal in
Russian, a scenario key overriding the kind's copy, a transient message holding the prompt until it
goes, right to left, every predefined kind has copy in both languages and a glyph.
Stories: `showcase/stories/permissions` (baselines under `snapshots/`).

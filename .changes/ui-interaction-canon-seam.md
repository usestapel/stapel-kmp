---
level: minor
modules: [stapel-runtime, stapel-config, stapel-analytics, stapel-testing, stapel-ui, stapel-ui-glass, stapel-ui-material3, stapel-shell, stapel-image-editor, stapel-permissions-ui, stapel-app, stapel-ui-testing, stapel-auth-ui, stapel-chat-ui, stapel-profiles-ui]
---
UI interaction canon, the seam: one identity per user-reactive element, test tags derived from it and off
in production builds, every interaction recorded from the same seam.

**Breaking**

- Test tags are off unless asked for. `StapelEnvironment.testTags` defaults to `false` under every posture
  (it no longer follows `Posture.Prototype`); it is on only when the environment sets `"testTags": true`
  (`StapelEnvironment(..., testTags = true)`, `StapelEnvironment.single(..., testTags = true)`) or a test
  uses `stapel-testing`'s `testEnvironment` (on by default) or `stapel-ui-testing`. With tags on the app logs
  `stapel.ui TEST TAGS ON` once at start (a release smoke asserts its absence). Every tag the library, the
  skins and the bricks write is gated (`LocalStapelTestTags`); a raw `testTag(` in a main source set fails
  `checkSourceRules` (G-U1).
- Wire renames of four brick props (the name `kind` is now the seam's interaction kind):
  `chat.conversation.opened` `kind` → `conversation`, `chat.message.sent` `kind` → `content`,
  `profiles.connections.filtered` `kind` → `list`, `permissions.prompt.answered` `kind` → `permission`.
  Dashboards reading them read the new names.
- `kind` is reserved: every seam record carries `kind` = `click` | `long_press` | `toggle` | `select` |
  `submit` | `edit` | `drag` | `swipe` | `scroll` | `refresh` | `key`. A catalogue that declares a prop named
  `kind` no longer compiles into a crash: outside a test kit the declaration is reported once
  (`stapel.canon <event>: the prop "kind" is reserved …`, ERROR) and the prop dropped, the event still
  declared and recorded; under a test kit it throws. The same rule covers every declaration break
  (malformed or duplicate name, free-text prop) and every value outside its declared set.
- Props are typed: `EventCatalog.event(name, description, "via" to Prop.oneOf("…", "menu", "swipe"))` with
  `Prop.oneOf` / `id` / `qualifiedId` / `languageTag` / `number` / `boolean` (the table of types:
  stapel-runtime `MODULE.md`, "Typed props"). The `"name" to "description"` form no longer compiles
  (`@Deprecated(level = ERROR)`): it declared free text, which the catalogue refuses, so a catalogue that
  merely compiled lost the prop at run time. It has **no automatic replacement** (no `ReplaceWith`): a value
  outside the chosen type is dropped at run time, so a blanket `Prop.id` would turn the compile error into
  a silent drop of every dotted or spaced value; choose each prop's type from what its values are. The
  overload stays in the binary for catalogues compiled against an earlier version (reported and dropped; a
  test kit throws). `Prop.qualifiedId` is a dotted lower-case id, `[a-z][a-z0-9_-]*(\.[a-z0-9_-]+)*`, 1-64
  characters: no upper case, `:` or `@` (a destination id, a lower-cased string key). `Prop.languageTag` is a
  BCP 47 tag, `[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*`, at most 35 characters. `profiles.language.changed`:
  `language` is a `Prop.languageTag` (`pt-BR`), sent only for a language of the list; the new `choice`
  (`device` | `language`) says which radio was picked (the device's language used to be `language=device`).
  `shell.action.tapped` `action` is the lower-cased label key.
- Events armed through a skin must declare the props the seam sends with them: `checked` (toggles, filter
  chips), `index` (tabs, pager), `destination` (navigation bar and rail), `value` (stepper), `depth` and
  `reached_end` (`interactionScroll`). A prop the event does not declare is dropped with one
  `stapel.canon <event>: the prop "<name>" is not declared (dropped)` ERROR line (a test kit throws), so an event declared without them
  records without its value.
- Event and mark names are 3 to 6 segments (`<area>.<object>[.<part>…].<action>`); a seventh segment is
  reported like any malformed name.
- `StapelEnvironment`'s constructor gained the trailing `testTags: Boolean = false` (and
  `StapelEnvironment.single` the same parameter): source-compatible, binary-incompatible for code compiled
  against the previous constructor (recompile).
- `stableKey(raw)` hashes high-entropy ids only (an unsalted 64-bit FNV-1a can be brute-forced for a small
  input space): an input that is all digits, phone-shaped or contains `@` is reported
  (`stapel.canon stableKey`, a test kit throws). Never hash a phone number, an e-mail or a sequential id into a
  tag.
- Tags of repeated elements are keyed `<base>#<key>`: `ChatTestTags.bubble(id)` and the other id helpers
  (`ChatTestTags.ROW`, `BUBBLE`, … are the bases), `AuthTestTags.sessionRow(sessionId)` (the session id is
  hashed with `stableKey`, never in the tag). A UI test that built these strings by hand uses the helpers.
- `Modifier.optionalTestTag` is `@Composable`; `stapel-ui-testing`'s state is per test: `setStapelContent { }`
  returns a `StapelUi` (`ui.act`, `ui.see`, `ui.scenario`, `ui.records`); `recordedAnalytics`,
  `runScenario` and the global `scenarioLines` are gone.

New in the lint (`stapel.lint`, `stapel-lint-rules`): `StapelRawTestTag` reports a raw `testTag(…)` and
`semantics { testTag = … }` in an app's main sources (G-U1, until now this repository's build only); an app's
existing sites are held by its `lint-baseline.txt` (`stapelLintBaseline`), new ones fail.

`interactionScroll(event, state, orientation = null)`: only input along the container's axis is the person's
scroll (a lazy state's own axis, else vertical; `Orientation.Horizontal` for a `horizontalScroll`).

`CanonViolations` keeps and logs at most 200 distinct lines; past the cap it logs one
`stapel.canon further violations suppressed` line and only counts the rest.

Build: `wasmJs` test-executable links run one at a time (a shared build service): each holds most of the
Kotlin daemon's heap.

New: `Tracking.id`, `Mark` (`EventCatalog.mark`, `marks`), `UntrackedReason`, `Untracked(mark, reason)`,
`FlowStep(flowId, mark)` (the string forms are deprecated), `InteractionKind`, names of 3 to 6 segments,
`CanonViolations`, `stableKey`, `instanceKey`, `InteractionObserver`. `stapel-ui`: `Modifier.stapelTestTag(tag)`
/ `stapelTestTag(tag, key)` / `stapelTagOf`, `Modifier.testTagsWindowRoot()` (Android dialogs, popups and
sheets expose tags as resource ids too), `TextFieldSpec` / `StapelTextField` take `event` (one `edit` on blur
after a change), `stapel.ui.interaction` (`interaction` with `onDoubleClick`, `interactionToggle`,
`interactionDrag` with `onCancel` and an accessibility action, `interactionScroll` recording only the
person's scrolling, `interactionTag`). `stapel-analytics`: per-name rate cap 20 per 10 s
(`AnalyticsOptions.rateLimit`), free-text prop values dropped (`stapel.analytics pii rejected <name> <prop>`),
`sampling-vectors.json` shared with the web and pinned by sha256. New module `stapel-ui-testing`.

Migration for an app:

1. UI tests that find elements by tag: `val ui = setStapelContent { … }` (or `StapelTestContent(ui) { … }`),
   then `ui.act(Events.X)` / `ui.see(Marks.Y)`.
2. Environments that UI tests or stands run against: `"testTags": true` in `stapel.environments.json`, passed
   to `StapelEnvironment.single(..., testTags = …)`. The generator must fail on a missing or unknown
   `posture` (the sample's `generateAppEnvironment` does).
3. Rename any event prop called `kind`; type every prop with `Prop.*`.
4. Move `Modifier.optionalTestTag` calls into a composable; replace raw `Modifier.testTag` with
   `Modifier.stapelTestTag` (keyed form for repeated elements, `stableKey` for personal ids).
5. Callers of `Untracked("…")`, `FlowStep(id)`, event-less `TextFieldSpec` / `StapelTextField` get a
   deprecation warning (an error under `allWarningsAsErrors`): declare a mark and pass
   `Untracked(mark, UntrackedReason.X)` / `FlowStep(id, mark)` / `event = …`.

This repository still carries 76 call-site `@Suppress("DEPRECATION")` (61 added by this change), 49 of them in
main sources (34 added): callers of `Untracked("…")`, `FlowStep(id)` and event-less text fields in the bricks,
the image editor, the showcase and tests. Moving them to marks is the follow-up; the count is the ratchet.

Consumer migration checklist (any app on the previous version):

- [ ] Every catalogue prop is typed (`"x" to Prop.oneOf(…)` / `id` / `qualifiedId` / `languageTag` / `number` /
      `boolean`); the `"x" to "description"` form no longer compiles and has no automatic replacement: pick
      each type from the prop's real values (MODULE.md table) — a value outside it is dropped at run time.
      `qualifiedId` values are lower-case dotted ids.
- [ ] No event declares a prop named `kind`; dashboards read the renamed brick props above.
- [ ] Events passed to skin components declare the props the seam sends (`checked`, `index`, `destination`,
      `value`, `depth` / `reached_end`).
- [ ] Event and mark names have 3 to 6 segments.
- [ ] UI tests render through `setStapelContent { }` (or `StapelTestContent`) and act through `ui.act` /
      `ui.see`; tags built by hand use the brick helpers (`ChatTestTags.bubble(id)`, `AuthTestTags.sessionRow`).
- [ ] Environments that UI tests, stands or release smokes run against set `"testTags": true` explicitly;
      production environments do not (a release smoke asserts the absence of `stapel.ui TEST TAGS ON`).
- [ ] The environment generator fails on a missing or unknown `posture`.
- [ ] Raw `Modifier.testTag` becomes `Modifier.stapelTestTag`, called from a composable (it reads
      `LocalStapelTestTags`); apply `stapel.lint` and commit the baseline it writes so new raw tags fail. The
      baseline is a ratchet, not the release guarantee: a raw tag it holds stays raw and still ships in
      release builds until it is moved to the seam.
- [ ] Instrumented UI tests (Android UI Automator / Espresso on a device, iOS XCUITest) run against a build
      whose environment sets `"testTags": true`; without it the app carries no tags for them to find.
- [ ] Repeated elements keyed by personal data use a non-personal key; `stableKey` only for high-entropy ids.
- [ ] Code compiled against the old `StapelEnvironment` constructor is recompiled.
- [ ] The release is consumed from a new local Maven directory labelled with the release commit, with
      `stapel.version` and the repository path moved in the same change (below).

Release step (maintainers): this note is a minor change while `VERSION_NAME` is still `0.0.1`. Do not
overwrite the coordinate an app already pins: bump `VERSION_NAME` (0.1.0), publish into a new local Maven
directory labelled with the release commit (`./gradlew publishToMavenLocal
-Dmaven.repo.local=<dir>/m2-<short sha>`; Gradle's `mavenLocal()` honours the property, or copy
`build/staging-repo` after `publishAllPublicationsToStagingRepository` to `<dir>/m2-<short sha>`), then move
the consumer's `stapel.version` and repository path to it in one change with the migration above.

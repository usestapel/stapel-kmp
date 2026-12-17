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
  `Prop.oneOf` / `id` / `qualifiedId` / `number` / `boolean`. The `"name" to "description"` form is
  deprecated and declares free text, which the catalogue refuses (reported and dropped; a test kit throws).
- Tags of repeated elements are keyed `<base>#<key>`: `ChatTestTags.bubble(id)` and the other id helpers
  (`ChatTestTags.ROW`, `BUBBLE`, … are the bases), `AuthTestTags.sessionRow(sessionId)` (the session id is
  hashed with `stableKey`, never in the tag). A UI test that built these strings by hand uses the helpers.
- `Modifier.optionalTestTag` is `@Composable`; `stapel-ui-testing`'s state is per test: `setStapelContent { }`
  returns a `StapelUi` (`ui.act`, `ui.see`, `ui.scenario`, `ui.records`); `recordedAnalytics`,
  `runScenario` and the global `scenarioLines` are gone.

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

Release step (maintainers): this note is a minor change while `VERSION_NAME` is still `0.0.1`. Do not
overwrite the coordinate an app already pins: bump `VERSION_NAME` (0.1.0), publish into a new local Maven
directory labelled with the release commit (`./gradlew publishToMavenLocal
-Dmaven.repo.local=<dir>/m2-<short sha>`; Gradle's `mavenLocal()` honours the property, or copy
`build/staging-repo` after `publishAllPublicationsToStagingRepository` to `<dir>/m2-<short sha>`), then move
the consumer's `stapel.version` and repository path to it in one change with the migration above.

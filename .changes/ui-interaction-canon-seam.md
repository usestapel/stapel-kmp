---
level: minor
modules: [stapel-runtime, stapel-config, stapel-analytics, stapel-testing, stapel-ui, stapel-ui-glass, stapel-shell, stapel-image-editor, stapel-permissions-ui, stapel-app, stapel-ui-testing, stapel-chat-ui, stapel-profiles-ui]
---
UI interaction canon, the seam (breaking: test tags are off by default). One identity per user-reactive
element: `Tracking.id`, from which the test tag is derived (`<name>` or `<name>#<key>`, `StapelEvent.at(key)`,
`Mark.at(key)`). New: `Mark` (`EventCatalog.mark`, `marks`), `UntrackedReason`, `Untracked(mark, reason)`,
`FlowStep(flowId, mark)` (the string forms are deprecated), `InteractionKind` sent as the prop `kind`
(reserved: a catalogue refuses an event prop named `kind`), names of 3 to 6 segments. `stapel-ui`:
`LocalStapelTestTags` (default false) gates every tag the library and the skins write (`optionalTestTag` is
now `@Composable`); the theme derives each spec's tag from its event; `TextFieldSpec` / `StapelTextField`
take `event` and record one `edit` on blur after a change; `stapel.ui.interaction` (`interaction`,
`interactionToggle`, `interactionDrag`, `interactionScroll`, `interactionTag`). `stapel-config`:
`StapelEnvironment.testTags` (default: prototype posture). `stapel-app` provides the flag, sets
`testTagsAsResourceId` on Android, logs `stapel.analytics NOT ARMED` once without a hub. `stapel-analytics`:
per-name rate cap 20 per 10 s (`AnalyticsOptions.rateLimit`, `stapel.analytics throttled <name> <n>`),
free-text prop values (over 64 characters or with whitespace) dropped (`stapel.analytics pii rejected <name>
<prop>`), shared `sampling-vectors.json`. `stapel-testing`: `testEnvironment(testTags = true)`. New module
`stapel-ui-testing` (`setStapelContent`, `act`, `see`, `hasInteraction`, `runScenario`). Event props renamed
to free `kind`: `chat.conversation.opened` `kind` → `conversation`, `chat.message.sent` `kind` → `content`,
`profiles.connections.filtered` `kind` → `list`, `permissions.prompt.answered` `kind` → `permission`.

Migration: a UI test that finds elements by tag wraps its content in `StapelTestContent` (or calls
`setStapelContent { }`); an app that runs UI tests against a built environment sets `"testTags": true` for
it (or keeps the prototype posture). Compose code that called `Modifier.optionalTestTag` outside a
composable moves the call into one. Callers of `Untracked("…")`, `FlowStep(id)`, event-less
`TextFieldSpec` / `StapelTextField` get a deprecation warning (an error under `allWarningsAsErrors`):
declare a mark and pass `Untracked(mark, UntrackedReason.X)` / `FlowStep(id, mark)` / `event = …`.
Dashboards reading the four renamed props read the new names.

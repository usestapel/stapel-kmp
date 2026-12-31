# stapel-recorder-ui — module map

## Provides
- `StapelRecorderScreen(recorder, account, spec, permissions, fallback)` and the stateless `RecorderScreen(availability,
  state, fallback, offerSettings, onIntent)`; `RecorderTags`, `RecorderUiEvents`, `RecorderUiBundle`.

## What an app supplies
- A `Recorder`; the `RecorderAccount` the ledger is told: a session of another account is not shown.
- `Permissions` (stapel-permissions): asks before a start, opens the settings after a refusal. Without it a refusal is
  only named. Its prompts need `StapelPermissionsHost` in the app.
- The `fallback` action shown when nothing can record (and after a failure).
- Copy overrides under `stapel.recorder.<key>`.

## Rules
- A missing recorder is said plainly, never drawn as a disabled record button.
- There is no discard button: throwing away a long recording needs a confirmation this scaffold does not draw.
- The session is the recorder's (`Recorder.active`): a screen made again goes on with it and can stop it. A command
  that was given is carried out also when the screen is gone.
- A session that runs is drawn whatever the capabilities say now: its Stop never disappears.
- A failure says how much sound is kept.
- The status is announced to a screen reader when it changes; time and levels are not.

## Tests
- `RecorderScreenTest` (skiko): the unavailable screen with the app's action; a fake session through its states, a screen made again,
  another account, permission asked and refused, what a failure keeps.
- Stories: `showcase/stories/recorder` (every state at 390 and 1200 dp).

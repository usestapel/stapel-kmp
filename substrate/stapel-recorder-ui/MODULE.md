# stapel-recorder-ui — module map

## Provides
- `StapelRecorderScreen(recorder, spec, fallback)` and the stateless `RecorderScreen(availability, state, fallback,
  onIntent)`; `RecorderTags`, `RecorderUiEvents`, `RecorderUiBundle`.

## What an app supplies
- A `Recorder`; the `fallback` action shown when nothing can record (and after a failure).
- Copy overrides under `stapel.recorder.<key>`.

## Rules
- A missing recorder is said plainly, never drawn as a disabled record button.
- There is no discard button: throwing away a long recording needs a confirmation this scaffold does not draw.
- The screen keeps its session while composed; an app that must keep it across navigation holds the session itself
  and uses the stateless screen.

## Tests
- `RecorderScreenTest` (skiko): the unavailable screen with the app's action; a fake session through its states.
- Stories: `showcase/stories/recorder` (every state at 390 and 1200 dp).

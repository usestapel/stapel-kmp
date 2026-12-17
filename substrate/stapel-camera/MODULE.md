# stapel-camera — module map

## Provides
- `CaptureSession(port, request, scope, memory, analytics, promptStore, onResult)` — the capture state machine;
  intents `start`, `proceed`, `declineRationale`, `shoot`, `retake`, `use`, `switchTo(device)`, `useSystemCamera`,
  `cancel`, `close`, `onVisibility`; `state: StateFlow<CaptureState>`, `result: StateFlow<PhotoCaptureResult?>`.
- `CameraPort` / `CameraStream` — the platform half (`platformCameraPort()`): `BrowserCameraPort` (wasmJs),
  `UnsupportedCameraPort` (Android, iOS, JVM). `FakeCameraPort` — scripted, for tests and stories.
- UI: `PhotoCaptureScreen(onResult, request, port, memory, promptStore)` (makes and owns the session),
  `CameraCaptureScreen(session)` (draws a session), `rememberCaptureScreen(request, port, memory, promptStore) { result -> }` (a launcher),
  `PhotoCapture.capturePhoto(request)` + `PhotoCaptureHost(capture)` (suspend form).
- `CaptureScreenRoute(port, memory, request, promptStore = the platform's permissions store)` — the screen as a
  `stapel-ui` `CameraRoute`: the preferred route
  of the seam's `BrowserCamera(transcoder, screen = CaptureScreenRoute())`, ahead of the system camera input;
  `CapturedPhoto.toPickedImage()` (a `blob:` preview in the browser).
- `PhotoRequest` (facing, max edge 1920, JPEG 0.92, ideal stream 1920 × 1080, scenario, explain, prompt timeout
  60 s, start timeout 10 s, `reviewIdleStop` = `REVIEW_IDLE_STOP` 15 s, `systemCameraOnDecline`), `CapturedPhoto`
  (bytes, size, facing; `toImageSource()`), `PhotoCaptureResult` (`Captured` / `Cancelled` /
  `Fallback(CaptureFailure)` / `SystemCamera`), `CaptureFailure`, `CameraMemory` (`InPage`),
  `CameraScenarios.Photo` (`camera.capture.photo`, Camera, Essential), `CameraEvents`, `CameraCaptureTags`,
  `CameraStrings` / `CameraUiBundle` (en, ru), `CameraCaptureColors`.

## State machine
```
Idle ─start─► Explaining ─proceed─► Requesting ─stream─► Starting ─first frame─► Live ⇄ Capturing ─► Preview ─use─► Done
  │  (granted: straight to Starting; refused: Failed(Denied); unavailable: Failed + Fallback at once)   │ retake ◄┘
  └ any state ─cancel / close / back / Esc─► Cancelled          Live ─switchTo─► Starting ─► Live (or back to the old one)
  page hidden: Starting/Live/Capturing ─► Paused (camera off) ─visible─► Starting ─► Live (same camera)
  Failed(reason) ─useSystemCamera─► result Fallback(reason)
  Explaining ─declineRationale─► result SystemCamera (request.systemCameraOnDecline) or Cancelled
  Preview ─15 s idle─► Preview with the camera off (retake reopens it)
```
Every transition and every failure reason is a test in `CaptureSessionTest`, `CaptureSessionLifecycleTest` and
`CaptureSessionAdversarialTest` (fake port: pending switches, hide/show storms, an end in review).

## Lifecycle guarantees (tested on the fake and in headless Chrome)
- No stream outlives the session: `use`, `cancel`, `close` (the screen leaving the composition), a failure,
  a page hide (`visibilitychange` / `pagehide`) and every timeout stop every track. `stop` is idempotent.
- A stream that arrives after its request was abandoned (timeout, close) is stopped on arrival by the port
  (`BrowserCameraTest.aStreamArrivingAfterTheTimeoutIsStopped`; inverted: it fails without the rule).
- Switching stops the current camera before opening the next (phones open one camera at a time); a failed
  switch reopens the previous camera, and only when that fails too is the capture `Failed`.
- A stream that ends by itself (unplugged, taken by a call) is reopened once; else `Failed(Interrupted)`. One
  `ended` listener at a time: stopping a stream cancels its listener, so restarts do not pile them up.
- The camera stays on during the review for `PhotoRequest.reviewIdleStop` (15 s), so a quick retake is
  instant; after that, or on a page hide, the photo stays and the camera goes off (the indicator too); retake
  reopens it.
- Intents run undispatched: `proceed` calls `getUserMedia` inside the person's tap.

## Fallback contract (for the camera seam)
- Known before anything is shown (`port.unavailable()`: no `getUserMedia`, an insecure page, a non-browser
  target): `rememberCaptureScreen`'s launcher answers `Fallback(reason)` **synchronously inside the click**,
  and `PhotoCaptureScreen` answers it at once without drawing. The caller opens its system camera input in
  that same gesture.
- Found while running (refused, no camera, busy, timeout, interrupted, error): the screen shows ONE failure
  panel (title and explanation per reason; for a refusal, where to allow the camera — the web has no
  settings deep link) with "Use the system camera instead". Its tap ends the capture with `Fallback(reason)`;
  `onResult` runs synchronously in that tap, so the file input opens inside a user gesture (browsers refuse
  `input.click()` without one; an automatic fallback after an asynchronous failure would be blocked).
  The caller shows no error of its own for any `Fallback`.
- `Cancelled` is the person closing; it never means "use the system camera".

## Camera seam (`stapel-ui`'s `StapelCamera` / `RoutedCamera`)
- `available` = `port.unavailable() == null` (synchronous: `getUserMedia` on a secure page); otherwise the
  seam skips the route without a gesture and opens the system camera input directly.
- "Not now" on our rationale never ends with no photo when the seam has a next route: the route sets
  `PhotoRequest.systemCameraOnDecline`, the session answers `SystemCamera` inside that tap and the route opens
  the next route with `CameraFallbackReason.Chosen` (gesture rule). With no next route it is a close (null).
  Dismissing the rationale without a button (outside tap, back) is a close either way.
- The permissions layer's record: the screen calls `getUserMedia` itself, so it writes the answer into the
  layer's `PermissionPromptStore` when `getUserMedia` settles (granted forgets a recorded refusal, a refusal is
  `SystemAnswer.Final`) and marks the browser layer's in-page grant (`__stapelPermissions.grantedInPage`), so a
  later camera ask elsewhere shows the right step. `CaptureScreenRoute(promptStore = …)`: pass the app's single
  store instance; the default is the platform's store (wasmJs: `localStorage` `stapel.permissions.state`; another
  store instance that already cached the state sees the write on its next load), null writes nothing.
- `Captured` → the picture (`toPickedImage()`; the seam normalises it to the request's policy); `Cancelled` →
  null; `Fallback(reason)` → `fallback.open(reason)` from the panel's tap (reasons: Denied → denied, Timeout →
  timeout, NoCamera / Unsupported / InsecureContext → no_camera, the rest → error); no next route → null.
- The seam's facing (`stapel.ui.CameraFacing`, Back / Front) becomes this module's; this module adds
  `Unknown` for cameras that do not report a direction.

## Browser (wasmJs, `BrowserCamera.kt`)
- `getUserMedia({video: {facingMode: {ideal}} | {deviceId: {exact}}, width/height: {ideal}}, audio: false})`;
  the microphone is never asked in photo mode.
- Error names → reasons: `NotAllowedError`/`SecurityError` → Denied; `NotFoundError` → NoCamera;
  `OverconstrainedError` → NoCamera (by id: the session retries by facing); `NotReadableError`/`AbortError` →
  InUse; anything else → Error. An insecure page has no `navigator.mediaDevices`: InsecureContext.
- Permission without a prompt: the Permissions API `camera` when it answers, plus the page's own grant (after
  one stream it reads granted unless the API says denied). Unknown is treated as "ask" (the rationale shows).
- Devices: `enumerateDevices()` `videoinput`s as the browser reports them (labels only after a grant); facing
  from `getCapabilities().facingMode`, the track's `facingMode`, else the label. Nothing is persisted by id;
  `CameraMemory` keeps facing + label and a label no longer listed falls back to the facing.
- Preview: `<video playsinline muted autoplay>` with `srcObject`, `object-fit: cover`; mirrored by CSS for any
  camera that is not a back camera. Photo: a canvas at the video's intrinsic size (scaled to `maxEdge`),
  `toBlob('image/jpeg', quality)`: upright as displayed, never mirrored, no EXIF (a pixel test feeds a
  red-left / blue-right canvas stream as a front camera with the preview mirrored and reads red on the left of
  the saved JPEG). The canvas is zero-sized right after `toBlob`, so repeated shots do not hold frames.
- Size and encoding: with the default `PhotoRequest` a photo is about 2 MP (ideal stream 1920 × 1080, at most
  1920 on its long side) and is JPEG-encoded twice — the grab at 0.92, then the camera seam's
  `normalizeCapture` re-encode under the request's policy (`DownscalePolicy.Capture`: 4096 box, 0.92). The
  second pass is kept: skipping it needs a "clean JPEG" flag on `stapel-ui`'s `PickedImage`, a released public
  class whose constructor would change, for one decode + encode of a 2 MP frame. An app that uploads at Full HD
  passes `DownscalePolicy.FullHd`, so the second pass is also the upload's downscale.

## Embedding decision: the `<video>` in a cut-out, never under Compose controls
Compose for web draws into one canvas; `HtmlElementView` places the element in an interop container that
follows the canvas in the DOM, so the element is ABOVE everything Compose draws and takes the pointer
input over its bounds (`EmbeddingTest.anHtmlElementSitsAboveEverythingComposeDraws`: the topmost node at a
point covered by a later Compose box is the HTML element; Chrome headless, CMP 1.12.2). The screen therefore
lays the picture in its own region between a Compose top bar and a Compose bottom bar
(`EmbeddingTest.theCaptureScreenPlaysTheVideoBetweenItsBarsAndStopsOnCancel` measures the video's rectangle),
and hides the element (CSS `visibility: hidden`, still running) while anything must cover it — the camera
picker sheet, the photo under review. Copying frames into Compose (`requestVideoFrameCallback` →
`createImageBitmap`) was not needed; it stays the fallback if a browser misplaces the element.

## UI rules
- Always a dark scheme (a nested `StapelTheme` with the app's skin, tokens, icons and layout; the system font
  resolver), so the shutter is white in both app themes. Colours only from roles (`CameraCaptureColors`:
  backdrop `surface-sunken`, shutter and ring `text`, record `error`) — no capture tokens exist in
  `@stapel/tokens` yet.
- Controls: close (top start), the camera picker (top end, only with more than one camera; a sheet of the
  cameras with front / back icons), the 76 dp white shutter (centred, safe-drawing insets), an empty slot at
  its start (`camera.slot.mode`) for the later red video button; review: Retake / Use photo.
- Keyboard: Space / Enter shoot, Esc closes; the platform back closes (through `StapelOverlay`). Screen-reader
  names on every control, the viewfinder and the photo; status lines are polite live regions.
- Every control records a `CameraEvents` event (kinds and counts only — never a label or id): opened,
  permission answered, picker opened {count}, switched {count, facing}, shot {via}, retaken, used, cancelled
  {via}, failed {reason}, fallback chosen {reason}.

## Video (later, additive)
`CaptureMode` has `Photo` only. Video adds a mode, `{audio: true}` in the constraints when asked (so the
microphone is asked only then), a `Recording` state between Live and Preview, a `MediaRecorder` on the stream
negotiated like `stapel-audio-platform`'s, the red button in `camera.slot.mode` (`CameraCaptureColors.record`),
and a `Captured` variant for a clip. Nothing here changes shape for it.

## VERIFY on real devices (not provable headless)
iOS Safari tab vs home-screen app (re-prompt rules after reload / relaunch; the in-page grant), iOS 18.2+
and 26: `playsinline` keeps the video inline; the preview element plays after being moved between
containers; frames decode while the element is attached only; portrait orientation of `videoWidth/Height` and
of the grabbed photo, also with the phone rotated under a portrait lock; the list and labels of several back
lenses; `facingMode: {ideal: 'environment'}` picks the wide camera; the label heuristic for localised labels;
the transient-activation window when the system camera input opens from the panel's tap (Chrome 5 s, Safari
VERIFY); `pagehide` / `visibilitychange` on lock and app switch; a call interrupting the camera
(`ended` → reopen). Android Chrome: the "allow this time" grant, several back cameras. Desktop: Continuity
Camera and Desk View on macOS, two webcams. The device checklist lives with the PR.

## Re-point when the interaction seam (PR #5) lands
- Drop the explicit `testTag`s where the tag derives from the event (`CameraCaptureTags` values stay as the
  published tags); shutter's raw `clickable` + `tracked` → the seam's interaction modifier.
- `CameraEvents` string props → typed props (`via`, `reason`, `facing`, `result` as enumerations; `count` as a
  number).
- `cameraString` → the module bundle lookup the seam provides, if it changes.

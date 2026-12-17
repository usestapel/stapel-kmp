---
level: minor
modules: [stapel-ui, stapel-image, stapel-image-codec, stapel-i18n]
---
Camera seam: take a photo through `StapelCamera`, a camera / gallery chooser, and the browser's system camera.

- ui: `StapelCamera` (`isCameraAvailable`, `rememberPhotoCapture(request, onCaptured)`), `StapelCamera.None`
  (default), `LocalStapelCamera`, `rememberPhotoCapture(facing, policy, camera, onCaptured): (() -> Unit)?`;
  `PhotoCaptureRequest(facing, policy)`, `CameraFacing { Back, Front }`. Answers the picker's `PickedImage`.
- ui: extension point `RoutedCamera(routes, transcoder)` over `CameraRoute`s (`available`, `rememberLauncher(request,
  fallback, onResult)`), `CameraFallback` (a final class only `RoutedCamera` constructs: `onClick(reason)` for the
  route's own control, `open(reason)` inside a click), `CapturePreview` (a re-encoded capture's preview),
  `CameraFallbackReason` (`no_camera`, `denied`, `timeout`, `error`, `chosen`); `normalizeCapture(picked,
  transcoder, policy, alwaysReencode = true, previewOf = null)`: a capture leaves the client with no metadata at
  all. A transcoder that throws answers null (`ui.camera.normalize_failed`); a capture kept as taken (undecodable,
  also under memory pressure: its EXIF/GPS goes to the server, which strips it) is counted by `ui.camera.kept`
  (`reason`). For chat-like uploads pass `DownscalePolicy.FullHd`: at the 4096 default a 12 MP photo is never
  downscaled (~100 MB peak in the wasm heap, 3–5 MB uploads).
- ui: `StapelImageSourceChooser` and `StapelImageSourceMenu` («Take a photo» / «Choose from gallery» through the
  `Menu` slot), `ImageSourceTags`; events `ui.image_source.chosen` (`source`) and `ui.camera.fell_back` (`reason`).
- ui (wasmJs): `BrowserCamera(transcoder, screen = null, input = BrowserCaptureInput())`, `BrowserCaptureInput`
  (a file input with `capture="environment"` / `"user"`, available on phone and tablet browsers only; a re-encoded
  capture's preview is a `blob:` of the prepared bytes, the original's URL revoked),
  `browserCaptureWorks()`.
- ui (wasmJs): every browser file input (`BrowserImagePicker` too) answers exactly once and leaves the page:
  outside a user gesture it ends at once with nothing and reports a `stapel.canon file input` violation (tests
  throw, apps log once); a new dialog ends the pending one; without a `cancel` event the window regaining focus
  with no pick for 1 s ends it.
- image: `DownscalePolicy.alwaysReencode` (default false; true re-encodes even a compliant file, no metadata kept),
  honoured by `planTranscode` and the codec. **Binary-incompatible on the JVM:** `DownscalePolicy` is a data class
  and gained a fifth constructor field, so its constructor and `copy` signatures changed; code compiled against
  an earlier `stapel-image` that constructs or copies a policy must be recompiled (source stays compatible). `DownscalePolicy.Capture` (4096 × 4096, JPEG 0.92, never kept under a byte ceiling), `CAPTURE_EDGE`,
  `CAPTURE_JPEG_QUALITY`.
- i18n: `CoreUiStrings.AddPhoto`, `TakePhoto`, `ChooseFromGallery` (en, ru, es).

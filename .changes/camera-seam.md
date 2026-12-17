---
level: minor
modules: [stapel-ui, stapel-image, stapel-i18n]
---
Camera seam: take a photo through `StapelCamera`, a camera / gallery chooser, and the browser's system camera.

- ui: `StapelCamera` (`isCameraAvailable`, `rememberPhotoCapture(request, onCaptured)`), `StapelCamera.None`
  (default), `LocalStapelCamera`, `rememberPhotoCapture(facing, policy, camera, onCaptured): (() -> Unit)?`;
  `PhotoCaptureRequest(facing, policy)`, `CameraFacing { Back, Front }`. Answers the picker's `PickedImage`.
- ui: extension point `RoutedCamera(routes, transcoder)` over `CameraRoute`s (`available`, `rememberLauncher(request,
  fallback, onResult)`), `CameraFallback.open(reason)`, `CameraFallbackReason` (`no_camera`, `denied`, `timeout`,
  `error`, `chosen`); `normalizeCapture(picked, transcoder, policy)`.
- ui: `StapelImageSourceChooser` and `StapelImageSourceMenu` («Take a photo» / «Choose from gallery» through the
  `Menu` slot), `ImageSourceTags`; events `ui.image_source.chosen` (`source`) and `ui.camera.fell_back` (`reason`).
- ui (wasmJs): `BrowserCamera(transcoder, screen = null, input = BrowserCaptureInput())`, `BrowserCaptureInput`
  (a file input with `capture="environment"` / `"user"`, available on phone and tablet browsers only),
  `browserCaptureWorks()`.
- image: `DownscalePolicy.Capture` (4096 × 4096, JPEG 0.92, never kept under a byte ceiling), `CAPTURE_EDGE`,
  `CAPTURE_JPEG_QUALITY`.
- i18n: `CoreUiStrings.AddPhoto`, `TakePhoto`, `ChooseFromGallery` (en, ru, es).

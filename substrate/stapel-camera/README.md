# stapel-camera

The in-app camera for Stapel clients. A capture session (our rationale before the browser's prompt, the
live picture, a camera picker when there are several cameras, the white shutter, the photo under review
with "use" / "retake") and its full-screen screen, drawn through `stapel-ui`'s skin in a dark scheme.
Photos are JPEG, upright, unmirrored and carry no EXIF. Every failure (no camera API, an insecure page,
a refusal, no camera, a busy camera, a timeout) is a typed `CaptureFailure`, reported as
`PhotoCaptureResult.Fallback` so the caller opens the system camera instead without an error of its own.

The browser implementation is `getUserMedia` with an HTML `<video>` (wasmJs). Android, iOS and the
desktop report the camera as unavailable for now (`UnsupportedCameraPort`).

Coordinates: `io.github.usestapel:stapel-camera` (all targets).

```kotlin
val takePhoto = rememberCaptureScreen(PhotoRequest(facing = CameraFacing.Back)) { result ->
    when (result) {
        is PhotoCaptureResult.Captured -> queue.add(result.photo.toImageSource())
        is PhotoCaptureResult.Fallback, PhotoCaptureResult.SystemCamera ->
            systemCameraInput()   // called inside the tap that ended it
        PhotoCaptureResult.Cancelled -> Unit
    }
}
StapelIconButton(StapelIcon("camera"), label, onClick = takePhoto, event = MyEvents.CameraOpened)
```

Through the camera seam (the chooser, chat attach, avatar): `LocalStapelCamera provides
BrowserCamera(transcoder, screen = CaptureScreenRoute())` — the screen first, the system camera input as its
fallback. Outside composition: `PhotoCapture().capturePhoto(request)` with one `PhotoCaptureHost(capture)` near the
app root. Register the copy (en, ru): `register(CameraUiBundle)`. Tests and stories drive the screen with
`FakeCameraPort`.

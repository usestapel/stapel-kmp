---
level: minor
modules: [stapel-camera]
---
Camera: new `stapel-camera`, the in-app camera for the web. `CaptureSession` is the capture state machine
(Idle → Explaining → Requesting → Starting → Live ⇄ Capturing → Preview → Done; Cancelled; Failed(reason);
Paused while the page is hidden) over a small `CameraPort`; the browser port opens `getUserMedia` from the
person's gesture, lists and switches cameras (the current one stops first), stops every track on use, cancel,
close, back, page hide and timeout (a stream arriving late is stopped on arrival), and grabs the photo from the
`<video>` through a canvas as an upright, unmirrored JPEG without EXIF. `PhotoCaptureScreen` /
`CameraCaptureScreen` draw it (dark scheme, the permissions layer's rationale before the prompt, a picker when
there are several cameras, the white shutter with a slot for the later red video button, review with use /
retake, a failure panel offering the system camera), with copy in en and ru (`CameraUiBundle`), declared
events (`CameraEvents`) and test tags (`CameraCaptureTags`). `CaptureScreenRoute` registers the screen as the preferred route of `stapel-ui`'s camera seam
(`BrowserCamera(transcoder, screen = CaptureScreenRoute())`). `rememberCaptureScreen` and
`PhotoCapture.capturePhoto` report `PhotoCaptureResult.Captured | Cancelled | Fallback(CaptureFailure)`.
Android, iOS and the desktop report the camera as unavailable. Stories: `showcase/stories/camera`.

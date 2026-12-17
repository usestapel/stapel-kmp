package stapel.camera

// Android: no in-app camera yet; a caller uses the system camera (the result is a fallback with Unsupported).
public actual fun platformCameraPort(): CameraPort = UnsupportedCameraPort

internal actual fun previewUrlOf(photo: CapturedPhoto): String? = null

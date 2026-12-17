package stapel.camera

// the desktop JVM: no in-app camera yet; a caller uses the system camera (the result is a fallback with Unsupported).
public actual fun platformCameraPort(): CameraPort = UnsupportedCameraPort

internal actual fun previewUrlOf(photo: CapturedPhoto): String? = null

// No in-app camera here, so no camera answer to record.
internal actual fun platformCameraPromptStore(): stapel.permissions.PermissionPromptStore? = null

package stapel.ui

/**
 * Whether a pointer press on a clickable element focuses it on this platform: Compose Multiplatform requests
 * focus on click on desktop and the web, never on iOS (`isRequestFocusOnClickEnabled`, foundation 1.12).
 */
internal expect val aPointerPressFocuses: Boolean

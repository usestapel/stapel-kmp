# stapel-ui

The paradigm-neutral UI substrate of Stapel clients (Compose Multiplatform, no Material): the theme
built from `stapel-tokens`, layout verdicts (size classes from the token breakpoints, THE page gutter,
touch targets, sheet-vs-modal), the `StapelSkin` slot seam (25 slots) with a Material-free `FoundationSkin`,
the `Stapel*` wrappers bricks call, and the composites that state UI rules once (`ErrorState`,
`EmptyState`, `LoadBoundary`, `LoadList`, `ConfirmDialog`, `StapelSnackbarHost`, `StapelPage`, `PickerSheet` /
`StapelSelect`, `StatusPage`, `SectionHeader`, `AdaptiveGrid`, the full-screen `StapelMediaViewer`), and the
image seams (`LocalStapelImages` to draw, `LocalStapelImagePicker` to pick; both load nothing by default).

Coordinates: `io.github.usestapel:stapel-ui`. Brick UI libraries compile against this module only;
the app picks the skin (`stapel-ui-material3` for Material 3, or its own).

```kotlin
StapelTheme(skin = FoundationSkin, tokens = AppTokens) {
    StapelPage(measure = PaneMeasure.Narrow) {
        StapelTextField(email, label = stapelString(AuthStrings.email), kind = TextFieldKind.Email)
        StapelButton(stapelString(AuthStrings.signIn), onClick = onSubmit, loading = busy, fillWidth = true)
        LoadBoundary(sessions, onRetry = reload) { list -> /* … */ }
    }
}
```

Pictures: `if (open != null) StapelMediaViewer(photos, initialIndex = open, onDismiss = { open = null })`;
`LocalStapelImagePicker provides MyPicker` makes attach controls appear (the default offers nothing).
A camera: `LocalStapelCamera provides BrowserCamera(PlatformImageTranscoder(io))` on the web (the native camera
on phones, nothing on a desktop until `stapel-camera`'s screen is passed as `screen`); places that offer both use
`StapelImageSourceChooser(onPicked = …) { open -> if (open != null) AttachButton(open) }`.

Replace one component project-wide: `object AppSkin : StapelSkin by Material3Skin { @Composable override fun Button(…) }`.

# stapel-glass

Backdrop glass for Compose Multiplatform: chrome that shows the content behind it, blurred and bent
at the rim, the way a floating tab bar or a round button looks on a current phone.

```kotlin
val backdrop = rememberGlassBackdrop()
Box {
    LazyColumn(Modifier.fillMaxSize().glassBackdrop(backdrop)) { /* the screen */ }
    Row(
        Modifier.align(Alignment.BottomCenter).height(58.dp).glass(
            backdrop,
            GlassStyle(
                cornerRadius = 100.dp,                       // capped at half the height: a pill
                tint = surface.copy(alpha = 0.56f),
                fallback = surface,                          // where the platform has no backdrop effect
                blur = 20.dp,
                lens = GlassLens(bevel = 6.dp, displacement = 9.dp),
                border = outline,
            ),
        ),
    ) { /* tabs */ }
}
```

One capture per screen, any number of glass surfaces above it. `glassSupport` says what the device
draws: blur and lens (iOS, desktop, Android 13+), blur only (Android 12), or the flat `fallback`
(Android below 12).

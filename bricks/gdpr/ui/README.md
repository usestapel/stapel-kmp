# stapel-gdpr-ui

The privacy page of Stapel clients (Compose Multiplatform, Material-free): closing the account behind a question, and the
panel of the sign-in screen that says when it closes and cancels it.

Coordinates: `io.github.usestapel:stapel-gdpr-ui` (depends on `stapel-gdpr`).

```kotlin
val app = stapelApp(PlatformContext()) {
    environment(environment)
    bricks(
        AuthBrick(),
        GdprBrick(
            ClosureOptions(
                // only if the app's backend cancels after its own check; the default keeps the service's token on the device
                cancellation = ClosureCancellation.Host(myCancel),
                // the app's own "confirm it is you", e.g. a fresh code
                confirmation = { accountId -> myConfirmation(accountId) },
            ),
        ),
    )
}
```

`AuthBrick` draws the panel by itself. An app with its own sign-in screen places
`ClosureOnSignIn(closure, refused, onCancelled)`. What an app must do, CORS first: `bricks/gdpr/domain/README.md`.

Replace one screen: `object MyScreens : GdprScreens by DefaultGdprScreens { override fun Privacy(…) }`, passed as
`GdprBrick(screens = MyScreens)`.

Stories of every state: `bricks/gdpr/demo` (in the showcase gallery).

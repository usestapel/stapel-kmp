# stapel-pwa

The installable web app at run time: how the page can be installed (Chromium's install dialog, iOS
Safari's manual Add to Home Screen, already installed), a newer build waiting to take over, and the Web
Push subscription. The build side is the web Gradle plugin's `stapelPwa { }` (manifest, icons, the service
worker with a versioned precache, the offline page and the page script this artifact reads).

```kotlin
// build.gradle.kts of the web app: plugins { id("io.github.usestapel.web") }
// stapelPwa { enabled = true; name = "Shop"; themeColor = "#1f6feb" }
val pwa = platformPwa()
when (pwa.install.collectAsState().value) {
    PwaInstall.Prompt -> Button(onClick = { scope.launch { pwa.requestInstall() } }) { Text("Install") }
    PwaInstall.IosManual -> Text("Share, then Add to Home Screen")
    else -> Unit
}
if (pwa.update.collectAsState().value == PwaUpdate.Waiting) Button(onClick = { pwa.applyUpdate() }) { Text("Update") }
```

Off the web, and on a page built without `stapelPwa`, `platformPwa()` is `StapelPwa.None`.

# stapel-cdn

Media domain library: the generated client of the `stapel-cdn` backend (`CdnApi`, models, typed
errors), the picture upload flow (`CdnUploader`, `UploadJob`, `UploadQueue`) and stapel-cdn as the
app's `stapel.wire.MediaUploader` — the seam other bricks store file references through (the
profiles brick's avatar). No Compose, no platform SDK.

Coordinates: `io.github.usestapel:stapel-cdn` (provisional group).

```kotlin
stapelApp(platform) {
    environment(AppEnvironment)
    bricks(AuthBrick(), ProfilesBrick())
    modules(imageCodecModule(), cdnModule())   // pictures are oriented, downscaled to Full HD and stripped before upload
}

val stored = koin.get<MediaUploader>().upload(MediaPurpose.Avatar, file) { sent, total -> /* progress */ }

// A composer's attachments: phases per item, bounded parallelism, cancel / retry, refs in display order.
val queue = UploadQueue(koin.get<CdnUploader>(), UploadTarget.Image("chat"), presenterScope)
queue.add(listOf(ImageSource(name, mime, size) { openPicked() }))
queue.items   // StateFlow: Queued → Preparing → Hashing → Checking → Uploading(sent, total) → Settling → Done
queue.refs    // ["chat/<sha256>", …] once done; queue.isSettled gates Send
```

Without `stapel-image-codec` the flow still runs (dedup, limits, retry, ladder wait) and sends
pictures as picked. End-to-end proof against a real backend: `bricks/profiles/e2e` (A-1: the avatar
upload with progress).

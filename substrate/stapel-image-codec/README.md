# stapel-image-codec

The platform pixel work behind `stapel-image`'s `ImageTranscoder` seam: before a picture is uploaded
it is decoded memory-bounded, turned upright by its EXIF orientation, fitted into the Full HD box
(1920 × 1080 in its own orientation, never upscaled) and re-encoded — JPEG 0.80, or PNG when it has
real transparency — with no metadata (no GPS, no camera data). A small compliant JPEG / WebP / HEIC
without location is sent untouched; a GIF is never transcoded; what this device cannot decode is
left to the server. No Compose, no Skia, no added libraries: Android `BitmapFactory` + the framework
`ExifInterface`, iOS ImageIO + CoreGraphics, desktop `javax.imageio`.

Coordinates: `io.github.usestapel:stapel-image-codec` (all targets).

```kotlin
stapelApp(platform) {
    bricks(ChatBrick())
    modules(imageCodecModule(), cdnModule())   // cdn's uploader picks the transcoder up
}

// or by hand:
val transcoder = PlatformImageTranscoder(dispatchers.io)
val prepared = transcoder.prepare(ImageSource(name, mime, size) { openPicked() }, DownscalePolicy.FullHd)
prepared.outcome   // Reencoded(from = 4032x3024, to = 1440x1080, Jpeg) | Kept(AlreadyCompliant | Animated | …)
```

# stapel-image

The pure image model of Stapel clients (no Compose, no Coil): the backend media DTO (`StapelImage`,
`VariantMeta`), the variant-ladder tier math shared with the web client, the request /
placeholder / error types a loader receives, and the upload half — the Full HD downscale policy, the
header reader and the `ImageTranscoder` seam a codec (`stapel-image-codec`) implements. Brick UI libraries draw images through `stapel-ui`
(`StapelAsyncImage`, `StapelAvatar(image = …)`), which compiles against this module only; the Coil 3
loader lives in `stapel-image-compose`, wired by the app.

Coordinates: `io.github.usestapel:stapel-image` (all targets).

```kotlin
val request = profile.photo.requestFor(slotWidthDp = 48f, slotHeightDp = 48f, density = 3f, fit = Fit.Cover)
// → the smallest ladder variant that does not upscale 144 px, the inline preview as the placeholder
val variant = chooseVariant(400f, 225f, 2f, imgAspect = 0.75, fit = Fit.Cover, image = photo) // "1080" w-branch
decodePreview("data:image/png;base64,…")   // only base64 image data URIs, anything else is null
```

Upload policy (numbers shared with the web client):

```kotlin
DownscalePolicy.FullHd.fit(PixelSize(4032, 3024))          // 1440x1080: box 1920 x 1080 in its own orientation
val header = readImageHeader(firstBytes)                    // Jpeg, 4032x3024, Rotate90, hasLocation = true
planTranscode(probe, DownscalePolicy.FullHd)                // Reencode(1080x1440) — turned, then measured
outputFormatFor(ImageFormat.Png, realAlpha = true)          // Png; opaque → Jpeg at 0.80
```

Edit model and the shared edit format (`stapel.image.edit`; the spec is in `MODULE.md`):

```kotlin
var edit = ImageEdit(PixelSize(4032, 3024))                         // upright source size
edit = edit.copy(shapes = edit.shapes + EditShape.Arrow(EditGeometry.PALETTE[0], 24f, from, to))
edit = edit.rotatedClockwise().copy(crop = EditRect(200f, 400f, 2400f, 2400f))
val json = ImageEditFormat.encode(edit)                             // {"format":"stapel.image-edit","version":1,…}
val same = ImageEditFormat.decode(json)
val prepared = renderer.render(source, edit)                        // ImageEditRenderer: stapel-image-codec on device
```

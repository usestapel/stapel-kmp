# stapel-image-codec — seams and invariants

- **Provides:** `PlatformImageTranscoder(ioContext)` (a `stapel.image.ImageTranscoder`),
  `PlatformImageEditRenderer(ioContext)` (a `stapel.image.edit.ImageEditRenderer`: the editor's working copy
  and the export of an edit) and `stapel.image.codec.di.imageCodecModule()` (binds both on
  `StapelDispatchers.io`; needs `runtimeModule()`).
- **The decision is not here.** What is kept, what is re-encoded and in which format is
  `stapel-image`'s pure policy (`planTranscode`, `outputFormatFor`, `keepSourceInstead`,
  `DownscalePolicy.fit`), shared with the web port. This module only answers the facts
  (stored size, orientation, location, animation) and does the pixels.
- **Flow:** header (first 256 KiB, `readImageHeader`) → GIF / animated → kept, never decoded →
  platform probe (bounds only) → plan → one bounded decode to upright pixels of exactly the target
  size → transparency scan → encode → keep the source instead when the re-encode was not needed and
  is not smaller.
- **Invariants (each a test in `src/codecTest`, run by the platform's own codec on JVM, the iOS
  simulator, Android host tests under Robolectric native graphics and a headless Chrome; fixtures encoded by the
  platform, EXIF built byte by byte with GPS and description sentinels):** a large photo lands in
  the box as JPEG; EXIF orientation is applied before measuring (a turned landscape becomes a
  portrait 1080 × 1440 with the stored left half on top) and the output says upright; GPS and other
  source metadata are absent from the output bytes and from the platform's own metadata reader
  (iOS ImageIO, Android ExifInterface; the JDK has none, the byte sentinels stand alone there); a
  compliant small JPEG is sent byte for byte; a compliant JPEG with a location is re-encoded; real
  transparency stays PNG at the reduced size with transparent pixels intact; an opaque PNG becomes
  JPEG; a GIF is kept and never decoded; an unrecognised or undecodable file is kept, never an error.
- **Edits** (`PlatformImageEditRenderer`): the plan is stapel-image's (`exportPlan`: output size, the
  source → output map, the `DrawOp` list); this module decodes, composes its decode → source map in front
  (EXIF orientation, decode scale) and executes the plan in one resample — Java2D (`Path2D`, `BasicStroke`
  round caps / joins, `TextLayout` outlines, SansSerif bold), Android `Canvas` (`Path`, `Paint`
  round caps / joins, `Typeface.SANS_SERIF` bold), iOS CoreGraphics + CoreText (paths, `CTLine` drawn in
  stroke then fill mode, the bold system UI font). An empty edit returns the original bytes untouched
  (`KeepReason.Unedited`); an edited picture is encoded once, already inside the upload box and under the
  keep ceiling (JPEG quality stepping down by 0.1 to 0.5 from the same pixels), so the uploader's
  transcoder keeps it as it is. The working copy is the upright picture at most 2048 on its long side,
  JPEG 0.92 (PNG with transparency), only for display.
- **Edit invariants (each a test in `src/codecTest/EditRenderContractTest`, on all three platforms):** the
  shared render vectors (stapel-image's `image-edit/render.json`, held equal to the constant by the jvm
  `RenderVectorFileTest`) — output size, pixel probes within 48 per channel, text ink boxes — for marks,
  a turned and cropped edit, a vertical flip, a large cropped and a large mirrored source; the same edit
  on a file stored turned with EXIF orientation 6 renders exactly like on the upright file; an empty
  edit (or a full-frame crop) passes the bytes through; the edited JPEG is kept by `prepareWith` as
  `AlreadyCompliant` (one encode in total); GPS is stripped; the working copy is bounded and upright; the
  decode keeps only the resolution the output needs. Text is held to geometry (ink box), never glyph
  pixels: each platform draws its own font.
- **The codec seam is suspending** (`Codec.probe/render/draw`, `Rendered.encode`): the browser decodes and
  encodes asynchronously. Internal; the public `PlatformImageTranscoder` / `PlatformImageEditRenderer` were
  already `suspend`.
- **Browser** (`BrowserCodec`): `createImageBitmap` with `imageOrientation: "from-image"` (the browser applies
  the EXIF turn) and `resizeWidth` / `resizeHeight` = the plan's upright target (an edit decodes at the
  display size over `editSampleSize`), drawn on an `OffscreenCanvas` 2D context (`setTransform` with the
  same map as Java2D; marks as `Path2D`-style strokes with round caps / joins and `bold <size>px sans-serif`
  text stroked then filled) and encoded by `convertToBlob` (JPEG at the policy's quality, PNG for real
  transparency; no metadata is ever written). The probe answers from the header for JPEG, PNG and WebP and
  decodes once for anything else; a format the browser cannot decode (HEIC in Chromium) is kept byte for byte
  with `KeepReason.Undecodable`, as on the desktop JVM. Tested in headless Chrome: the whole shared contract
  (`CodecContractTest`, `EditRenderContractTest` with the render vectors, `PrepareTest`) plus WebP input
  (opaque → JPEG, transparent → PNG) and HEIC (`BrowserCodecTest`); fixtures drawn on an `OffscreenCanvas`
  and encoded by Chrome, EXIF spliced in byte by byte.
- **Memory:** Android `inSampleSize` and JVM `setSourceSubsampling` decode at the power of two that
  stays above the target (`sampleSizeFor`: a 48 MP photo becomes 3 MP for a Full HD target); iOS
  `CGImageSourceCreateThumbnailAtIndex` with `kCGImageSourceThumbnailMaxPixelSize` = the target's long
  edge. The encoded source is read whole on iOS (bounded by the intake ceiling); decoded pixels never are.
- **Edit decode bound:** iOS decodes straight to the needed size (`CGImageSourceCreateThumbnailAtIndex`,
  at most 2048). Android `inSampleSize` and JVM `setSourceSubsampling` are integer subsampling: the decode
  takes the largest power of two that keeps the needed long edge (at most 2048, `neededLongEdge`), so it
  is at most twice the working resolution per side — a 48 MP photo decodes at 1/4, a 12 MP one (4032 ×
  3024) still whole when a crop needs the full 2048 working edge. A tighter bound needs a region decoder
  (`BitmapRegionDecoder`, ImageIO source regions) and is not built.
- **Platform notes:** iOS calls are all ≤ iOS 12 API (no availability guard under the 15.0 floor).
  Android reads orientation / GPS of non-JPEG files with the framework `ExifInterface` (WebP and HEIF
  from API 28); when it cannot say, the location is unknown and the picture is re-encoded.
  The desktop JVM decodes JPEG, PNG and BMP only: WebP, HEIC and AVIF are kept for the server.
- **Do not:** decide policy here; copy any source metadata into an output; decode at full size;
  read the platform clock or dispatchers (the IO context is injected).
- **Not covered:** the browser's memory bound (with a resize `createImageBitmap` hands back only the target's
  pixels; whether the engine decodes at full resolution first is not measured); Firefox and Safari (only
  Chrome runs the tests); device behaviour (the Android path runs on Robolectric's Skia on the host, the
  iOS path on the simulator); HEIC / WebP / AVIF fixtures (no encoder for them in the test JVM and
  Robolectric; iOS can decode HEIC, untested); CMYK JPEG on the JVM (kept, untested).

# stapel-image-codec — seams and invariants

- **Provides:** `PlatformImageTranscoder(ioContext)` (a `stapel.image.ImageTranscoder`) and
  `stapel.image.codec.di.imageCodecModule()` (binds it on `StapelDispatchers.io`; needs `runtimeModule()`).
- **The decision is not here.** What is kept, what is re-encoded and in which format is
  `stapel-image`'s pure policy (`planTranscode`, `outputFormatFor`, `keepSourceInstead`,
  `DownscalePolicy.fit`), shared with the web port. This module only answers the facts
  (stored size, orientation, location, animation) and does the pixels.
- **Flow:** header (first 256 KiB, `readImageHeader`) → GIF / animated → kept, never decoded →
  platform probe (bounds only) → plan → one bounded decode to upright pixels of exactly the target
  size → transparency scan → encode → keep the source instead when the re-encode was not needed and
  is not smaller.
- **Invariants (each a test in `src/codecTest`, run by the platform's own codec on JVM, the iOS
  simulator and Android host tests under Robolectric native graphics; fixtures encoded by the
  platform, EXIF built byte by byte with GPS and description sentinels):** a large photo lands in
  the box as JPEG; EXIF orientation is applied before measuring (a turned landscape becomes a
  portrait 1080 × 1440 with the stored left half on top) and the output says upright; GPS and other
  source metadata are absent from the output bytes and from the platform's own metadata reader
  (iOS ImageIO, Android ExifInterface; the JDK has none, the byte sentinels stand alone there); a
  compliant small JPEG is sent byte for byte; a compliant JPEG with a location is re-encoded; real
  transparency stays PNG at the reduced size with transparent pixels intact; an opaque PNG becomes
  JPEG; a GIF is kept and never decoded; an unrecognised or undecodable file is kept, never an error.
- **Memory:** Android `inSampleSize` and JVM `setSourceSubsampling` decode at the power of two that
  stays above the target (`sampleSizeFor`: a 48 MP photo becomes 3 MP for a Full HD target); iOS
  `CGImageSourceCreateThumbnailAtIndex` with `kCGImageSourceThumbnailMaxPixelSize` = the target's long
  edge. The encoded source is read whole on iOS (bounded by the intake ceiling); decoded pixels never are.
- **Platform notes:** iOS calls are all ≤ iOS 12 API (no availability guard under the 15.0 floor).
  Android reads orientation / GPS of non-JPEG files with the framework `ExifInterface` (WebP and HEIF
  from API 28); when it cannot say, the location is unknown and the picture is re-encoded.
  The desktop JVM decodes JPEG, PNG and BMP only: WebP, HEIC and AVIF are kept for the server.
- **Do not:** decide policy here; copy any source metadata into an output; decode at full size;
  read the platform clock or dispatchers (the IO context is injected).
- **Not covered:** device behaviour (the Android path runs on Robolectric's Skia on the host, the
  iOS path on the simulator); HEIC / WebP / AVIF fixtures (no encoder for them in the test JVM and
  Robolectric; iOS can decode HEIC, untested); CMYK JPEG on the JVM (kept, untested).

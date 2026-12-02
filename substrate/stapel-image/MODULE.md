# stapel-image — seams and invariants

- **Provides (display):** `StapelImage` / `VariantMeta` / `Branch` / `PreviewKind` (the wire DTO, snake_case on the
  wire, unknown keys ignored by the shared `Json`), `Fit`, `pickTier`, `limitingAxis`, `chooseVariant`,
  `ImageRequest`, `ImagePlaceholder` (`None`, `Preview`), `ImageError` (`Http`, `Network`, `Decode`,
  `Refused`, `NoLoader`), `decodePreview`, `StapelImage.requestFor`, `StapelImage.placeholder`, `upgradeOnly`.
- **Provides (upload):** `DownscalePolicy` (`FullHd`: box 1920 × 1080 in the picture's own orientation,
  JPEG 0.80, keep under 1 MiB), `PixelSize`, `sampleSizeFor`, `ImageFormat`, `ExifOrientation` (+ `matrix`),
  `ImageHeader` / `readImageHeader` (format, size, orientation, location, alpha, animation from the
  first bytes), `ImageProbe`, `TranscodePlan` / `planTranscode`, `outputFormatFor`, `keepSourceInstead`,
  `normalizedFileName`, and the seam `ImageTranscoder` (`ImageSource` → `PreparedImage` with a
  `PrepareOutcome`; `ImageTranscoder.Passthrough` keeps everything).
- **Seams:** brick UI draws through `stapel-ui`'s `LocalStapelImages` (Coil in `stapel-image-compose`);
  brick domain prepares uploads through `ImageTranscoder` (the platform codec in `stapel-image-codec`,
  wired by the app). No loader or codec type ever reaches a brick.
- **Invariants (each a test):** the tier math picks what the web picks for the web's own vectors
  (`TiersTest`); only a `data:image/<type>;base64,` URI becomes a placeholder, never fetched; a medium
  that is not a picture loads its poster, never itself, and nothing without one; a zero-sided slot
  loads nothing; the on-screen variant is only ever upgraded (`upgradeOnly`). Upload policy
  (`DownscalePolicyTest`, `TranscodePlanTest`, `ImageHeaderTest`): never upscale; the box applies in
  the picture's own orientation and after the EXIF turn; a GIF or anything animated is kept; a
  compliant file is kept only when it is JPEG / WebP / HEIC, upright, known to carry no location and
  known to weigh ≤ 1 MiB (unknown counts against keeping); real or undetermined transparency on an
  alpha-capable source re-encodes as PNG; EXIF is read in both byte orders, XMP makes location
  unknown, a truncated EXIF block makes it unknown.
- **The numbers are shared with the web port verbatim** (`DownscalePolicy` companion constants and
  the vectors in `DownscalePolicyTest`).
- **Pure:** rank 0 in the substrate table, no project dependencies; `commonMain` uses only
  kotlinx.serialization, kotlinx-io and the standard library (wasm-ready).
- **Not here:** SVG rendering (`StapelSvg` of ARCH-UI §7 is not built), pixel decoding (the loader's
  for display, `stapel-image-codec`'s for upload).

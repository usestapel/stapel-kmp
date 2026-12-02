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
- **Provides (edit, `stapel.image.edit`):** the editor's pure model and THE cross-platform edit format —
  `ImageEdit` (`source`, `shapes`, `crop`, `quarterTurns`, `mirrored`), `EditShape` (`Pencil`, `Line`, `Arrow`,
  `Rect`, `Text`, `Unknown`), `EditColor`, `EditTool`, `EditThickness`, `EditGeometry` (every shared number),
  `scaleFactor` / `lineWidthFor` / `fontSizeFor`, `arrowHead`, `outlineColorFor`, `textBaselines`,
  `isMeaningful`, `shapeFor`, the crop rules (`clampCrop`, `cropHandleAt`, `grabRadius`, `resizeCrop`,
  `resizeCropLocked`, `moveCrop`, `centeredAspectCrop`, `shapesOutside`), the transforms (`rotatedClockwise`,
  `rotatedCounterClockwise`, `mirroredHorizontally`, `mirroredVertically`, `sourceToFrame`), the drawing plan
  (`drawOps` → `DrawOp.Stroke` / `DrawOp.TextLine`, `pencilPath`, `renderPlan`, `exportPlan`, `outputSize`),
  `ImageEditFormat` (JSON) and the seam `ImageEditRenderer` (`workingCopy`, `render`; implemented by
  `stapel-image-codec`'s `PlatformImageEditRenderer`). `KeepReason.Unedited`: an empty edit sends the original.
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
- **Edit invariants (each a test):** the shared vectors in `src/commonTest/resources/image-edit/` run verbatim
  (`VectorsTest`; the Kotlin constants in `EditVectors.kt` are held equal to the files by the jvm
  `VectorFilesTest`); the source → frame map and the edit transforms agree after any sequence of turns
  and flips (`EditModelTest`); a shape drawn, turned and cropped lands where expected; the canonical
  output is a fixed point of read + write.
- **The numbers are shared with the web port verbatim** (`DownscalePolicy` companion constants and
  the vectors in `DownscalePolicyTest`).
- **Pure:** rank 0 in the substrate table, no project dependencies; `commonMain` uses only
  kotlinx.serialization, kotlinx-io and the standard library (wasm-ready).
- **Not here:** SVG rendering (`StapelSvg` of ARCH-UI §7 is not built), pixel decoding (the loader's
  for display, `stapel-image-codec`'s for upload).

## The image edit format (`stapel.image-edit`, version 1)

One JSON document describes everything done to a picture; the picture itself is never in it. Every
client — this library, the web port — reads and writes the same document, and an export always
starts from the pristine source plus the document, so nothing is encoded twice.

```json
{
  "format": "stapel.image-edit",
  "version": 1,
  "source": {"width": 4032, "height": 3024},
  "quarterTurns": 1,
  "mirrored": false,
  "crop": {"x": 200, "y": 400, "width": 2400, "height": 2400},
  "shapes": [
    {"type": "arrow", "color": "#e5484d", "width": 24, "points": [{"x": 600, "y": 900}, {"x": 1400, "y": 1500}]},
    {"type": "pencil", "color": "#0091ff", "width": 24, "points": [{"x": 300, "y": 2000}, {"x": 340, "y": 2050}, {"x": 420, "y": 2080}]},
    {"type": "rect", "color": "#30a46c", "width": 24, "rect": {"x": 1500, "y": 1600, "width": 600, "height": 400}},
    {"type": "line", "color": "#1a1a1a", "width": 12, "points": [{"x": 100, "y": 100}, {"x": 900, "y": 100}]},
    {"type": "text", "color": "#ffffff", "size": 104, "points": [{"x": 620, "y": 700}], "text": "Tap here\nthen here"}
  ]
}
```

**Coordinate space (the frame).** `source` is the picture's size as displayed: the stored pixels turned
upright by the file's EXIF orientation, at full resolution. The frame is that upright picture turned
`quarterTurns` × 90° clockwise (0..3) and then, when `mirrored`, flipped left to right; its size is
`source` with the sides exchanged after an odd number of turns. Every coordinate in `crop` and
`shapes` is a frame pixel: origin top-left, x right, y down, fractions allowed. A vertical flip is
`mirrored` plus two turns. The output is the frame cut to `crop` (the whole frame when absent). An
implementation working on a downscaled copy maps by `copy long edge / source long edge`.
A source pixel `(x, y)` of an upright `W × H` picture lands, per clockwise turn, at `(H − y, x)` (the
size becoming `H × W`), then, when mirrored, at `(frameWidth − x, y)` (`sourceToFrame`).

**Shapes.** Colours are `#rrggbb` (the palette: `#e5484d`, `#f5a524`, `#30a46c`, `#0091ff`, `#ffffff`,
`#1a1a1a`). Strokes (`pencil`, `line`, `arrow`, `rect`) carry `width`, a stroke width in frame pixels,
and are drawn with round caps and round joins: `line` and `arrow` join their first and last point;
`arrow` adds two legs at its last point, ±30° to the shaft, `max(3.5 × width, 10)` long but at most
40 % of the shaft; `pencil` is a smooth curve — quadratic segments through the midpoints of its
points, each point the control, a straight segment to the last point; `rect` strokes `rect`, the
stroke centred on its edge. `text` carries `size` (the font size in frame pixels), its top-left in
`points[0]`, and `text` (`\n` breaks lines): line `i` sits on the baseline `y + size × (1 + 1.25 i)`
starting at `x`, in the platform's bold sans-serif (700), outlined first with `max(2, size / 6)` in the
outline colour (`#1a1a1a` when the BT.601 luma `(299 r + 587 g + 114 b) / 1000` of the colour is
above 160, else `#ffffff`) and filled over it. Text stays horizontal under turns and flips; only its
anchor moves. New marks use the thickness table — line 3 / 6 / 10, text 16 / 26 / 38 — times
`clamp(frame long side / 1000, 1, 6)`, rounded half up.

**Meaningful.** A rectangle at least 2 × 2, a line or arrow at least 2 px long, a pencil of at least 2
points, a non-blank text. Readers drop anything else; writers never write it.

**Writing** is canonical: keys in the order above, `crop` omitted when absent or full-frame, colours lower
case, numbers rounded to two decimals and written without a fraction when whole.
**Reading** is tolerant: unknown top-level and shape fields are ignored; a shape of an unknown `type` is
kept as it is and written back verbatim (never drawn, but not lost when an older client re-saves); a
known shape with a missing or malformed field (bad colour, non-positive width, too few points) is
dropped; `crop` is clamped into the frame (32 px minimum side); `quarterTurns` is taken modulo 4. A
`version` above 1 is read by the same rules (versions only add; a breaking change takes a new
`format`). Only a missing or foreign `format`, a missing or non-positive `version` or a `source`
without a positive width and height refuses the document.

**Rendering an edit.** Decode the source bounded to the working resolution (long side 2048), map it
through the turns, the mirror and the crop in one affine step, draw the marks, size the output as the
crop measured at the working resolution then fitted into the upload policy's box (`outputSize`), and
encode once (JPEG at the policy's quality, stepping down by 0.1 to 0.5 while above the keep ceiling; PNG
for real transparency), without metadata. An empty edit (no shapes, no cutting crop, no turn, no mirror)
sends the original bytes untouched.

**The two legacy shape lists** (the mobile editor and the web panel before this format) map in
directly: wrap the list in a document whose `source` is the size the list was drawn on (the web: the
picture's natural size; the mobile editor: its working bitmap, long side ≤ 2048) with `quarterTurns`,
`mirrored` and `crop` from the mobile edit (crop and shapes already in its turned frame). A legacy
`text` shape carries its font size in `width`: readers take `width` when `size` is absent, writers
write `size`. Legacy text was weight 600 with a shadow; this format draws 700 without one (a shadow
does not render alike on three canvases), and the legacy web panel's `textBaseline = "top"` becomes the
explicit baseline rule above.

**Test vectors** (`src/commonTest/resources/image-edit/`, plain JSON, run verbatim by a port):
`geometry.json` (scale factor, line and font sizes, arrow heads, outlines, meaningful shapes, text
baselines, crop clamping, handle hits, grab radius), `transforms.json` (turn / flip sequences and the
source → frame map), `format-read.json` (canonical writing, tolerant reading, refusals; its first case is
the example above), `render.json` (a four-quadrant source, edits, expected output size, pixel probes
and text ink boxes, for any renderer).

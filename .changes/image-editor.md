---
level: minor
modules: [stapel-image, stapel-image-codec, stapel-image-editor]
---
Images: an editor and one edit format for every client. `stapel-image` gains `stapel.image.edit` — the
edit model (`ImageEdit`: marks, crop, quarter turns, mirror, in pixels of the upright source turned and
mirrored), the shared geometry (thicknesses, arrow heads, text baselines and outlines, meaningful shapes,
crop rules, transforms, the drawing plan) and `ImageEditFormat`, the versioned JSON form
(`"format": "stapel.image-edit", "version": 1`; tolerant reading, unknown shapes kept) with JSON test vectors
for a web port in `src/commonTest/resources/image-edit/`, plus the `ImageEditRenderer` seam and
`KeepReason.Unedited`. `stapel-image-codec` implements it (`PlatformImageEditRenderer`, bound by
`imageCodecModule()`): bounded working copy, export through the same plan on Java2D, Android Canvas and
CoreGraphics + CoreText, encoded once inside the upload box; an empty edit sends the original bytes. New
`stapel-image-editor`: `ImageEditor` (pencil, arrow, line, rectangle, text; crop with a fixed aspect and a
circle guide; turns and flips; pinch-zoom and pan; bounded undo / redo; discard confirmation) and
`ImageConfirmOverlay`, drawn through the skin's slots, copy in en and ru (`ImageEditorBundle`).

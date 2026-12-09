---
level: minor
modules: [stapel-image-codec]
---
Image codec in the browser.

- The platform codec seam (`Codec`, `Rendered`, internal) is suspending; `PlatformImageTranscoder` and
  `PlatformImageEditRenderer` keep their public (already suspending) signatures, so the ABI dumps do not move.
- `wasmJs`: a real codec instead of keeping every picture. `createImageBitmap` decodes upright (EXIF
  orientation applied) at the planned size, an `OffscreenCanvas` draws (edits and marks included) and
  `convertToBlob` encodes JPEG at the policy's quality or PNG for real transparency, with no metadata. A
  picture the browser cannot decode (HEIC in Chromium) is kept as it is with `KeepReason.Undecodable`.
- The shared codec and edit-render contract tests run in a headless Chrome too.

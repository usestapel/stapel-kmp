---
level: minor
modules: [stapel-image, stapel-image-codec, stapel-cdn]
---
Images: client-side preparation before upload — EXIF orientation applied, Full HD box (1920 × 1080 in
the picture's own orientation, never upscaled), JPEG 0.80 or PNG for real transparency, no metadata
(GPS stripped), small compliant JPEG / WebP / HEIC (≤ 1 MiB, upright, no location) sent untouched,
GIFs never transcoded. New `stapel-image-codec` (Android BitmapFactory, iOS ImageIO, JVM ImageIO)
behind `stapel-image`'s `ImageTranscoder`. `stapel-cdn`: `CdnUploader` / `UploadJob` / `UploadQueue`
with named phases, SHA-256 dedup through `file/exists/`, device-side limits, checkpointed retry,
cancel and a bounded wait for the variant ladder; `cdnModule()` now binds it as the `MediaUploader`.

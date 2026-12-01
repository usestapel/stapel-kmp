# stapel-glass — seams and invariants

- **Provides:** `GlassBackdrop` / `rememberGlassBackdrop`, `Modifier.glassBackdrop` (capture),
  `Modifier.glass` (draw), `GlassStyle`, `GlassLens`, `GlassSupport` / `glassSupport`.
- **No Stapel dependency:** Compose UI only. Colours, radii and the choice of what is glass belong to
  the caller (the glass skin); nothing here reads tokens.
- **How it draws:** the backdrop content is recorded into a graphics layer and drawn in place; a glass
  surface replays that layer, shifted to its own position, into a layer of its own carrying the render
  effect (blur, then the lens shader), clipped to the rounded rectangle; then the tint, the hairline
  and the element's content.
- **Platform seam** (`glassEffect`, `platformGlassSupport`): Android `RenderEffect` (API 31) and
  `RuntimeShader` (API 33); Skia `ImageFilter` on iOS and desktop. The lens is one shader source
  (`LENS_SHADER`) both compile.
- **Invariants (each a pixel test in `GlassTest`):** sharp glass shows exactly what is behind it; blur
  mixes across a seam and does not darken the edges (clamped); the lens moves samples only inside the
  bevel, toward the centre; magnification keeps the centre fixed; the glass follows the backdrop when
  the content changes; **glass inside its own backdrop draws the fallback** — it never samples itself.
- **Shape:** a rounded rectangle with one radius, capped at half the shorter side. Other shapes are
  not offered: the lens needs the shape's distance field.
- **Not here:** specular highlights and inner shadows; a tint that adapts to the backdrop's
  luminance; a wasm target. The Android paths compile and are exercised on a device only — there is
  no emulator in CI, so `GlassTest` proves the Skia path.

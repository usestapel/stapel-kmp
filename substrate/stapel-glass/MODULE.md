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
  the content changes; **glass inside its own backdrop draws the fallback** — it never samples itself,
  including glass drawn in a graphics layer of its own inside the captured content (an alpha, a
  transform, a lazy row), which is drawn after the capture, not during it.
- **Sampling loops are refused by the layout tree:** `glassBackdrop` marks its node (a traversable
  modifier node). A `glass` surface samples its backdrop only when that capture's content is not around
  it (its own node's earlier modifiers included) and every capture around it is also around that
  content; otherwise it draws the fallback. The first part stops glass sampling the capture it is drawn
  in; the second stops glass in one capture sampling a sibling capture whose glass samples back (along
  any chain of sampling the captures lie strictly deeper, so none returns). A timing flag set while the
  capture records cannot see a descendant that has its own layer: sampling then put the capture's
  layer inside itself (a native stack overflow in Skia, recursion in Android's `prepareTree`). A
  page's floating bar next to its own capture, both inside a shell's capture, still samples the page
  (`GlassTest`: self, sibling and nested shell / card / button / page bar).
- **Shape:** a rounded rectangle with one radius, capped at half the shorter side. Other shapes are
  not offered: the lens needs the shape's distance field.
- **Not here:** specular highlights and inner shadows; a tint that adapts to the backdrop's
  luminance; a wasm target. The Android paths compile and are exercised on a device only — there is
  no emulator in CI, so `GlassTest` proves the Skia path.

# showcase/gallery

Unpublished. The Stapel showcase: every story catalogue of the repository — `showcase/stories/*`
(stapel-ui: foundations, one story per `StapelSkin` slot, composites) and every `bricks/<brick>/demo`
— discovered at build time by the `stapel.showcase-gallery` plugin (generated registry, no list to
edit). Run it:

    ./gradlew :showcase:desktop:run
    ./gradlew :showcase:desktop:run --args="--open /s/ui/button?skin=Foundation&mode=Both"

- **Navigation** on `stapel-navigation`: start page, a page per catalogue (its families), a page per
  story; every page has a route and a link (`stapel-showcase://s/<catalogue>/<story>?…`, the start page at `stapel-showcase://`).
  Search over titles, ids, groups and descriptions.
- **Global controls**, applied to every canvas and mirrored in links: skin (Material 3 / Foundation),
  theme preset, light / dark / both side by side, locale (every locale a catalogue ships), size class
  (phone 390 / tablet 768 / desktop 1280 frame; a state that declares its own `width` keeps it), text
  scale (100–200 %), reduce motion, RTL.
- **Story page:** Playground (canvas, knobs with per-knob and global reset, event log), States (every
  named state side by side), Matrix (cross product of choice and flag knobs), Anatomy (numbered part
  outlines), Usage (id, coverage, states, knobs, snippet); "copy story id" and "copy link".
- **Screenshots and docs:** `recordScreenshots` / `verifyScreenshots` (macOS) and `exportCatalog`,
  see docs/gates.md; `checkDemoCoverage` is the coverage gate. The renderer (`renderSettled`,
  `tools/Snapshots.kt`) is deterministic by construction: the scene's coroutines (effects, the
  recomposer) run on a `FrameDispatcher` that only runs work on the render thread between frames (the
  AWT event thread, which lifecycle owners require), delays resolve on the frame clock's virtual time;
  frame 0 at 0, then frames at the fixed frame time (1 s) until a frame leaves no invalidation and no
  queued work (20 frames at most, at the same time, so an endless animation draws the same picture).
  The measuring pass settles the same way. "An effect has not run yet" is not an outcome
  (`SnapshotToolTest.theRecorderRunsEveryEffectBeforeItReadsThePicture`; the old two-frame render fails it).

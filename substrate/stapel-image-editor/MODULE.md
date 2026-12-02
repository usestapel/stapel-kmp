# stapel-image-editor — seams and invariants

- **Provides:** `ImageEditor(picture, state, onCancel, onDone)` and its state (`ImageEditorState`,
  `rememberImageEditorState`, `ImageEditorOptions` with `Avatar`, `EditorMode`), the confirm overlay
  (`ImageConfirmOverlay` → `EditedPicture`), `EditedPicturePreview`, picture loading (`EditablePicture`,
  `rememberEditablePicture`, `PictureLoad`), the shared Compose drawing (`drawEdited`, `drawMarks`,
  `rememberMarkTextMeasurer`), `EditHistory`, `EditorViewport`, the copy (`ImageEditorBundle`,
  `ImageEditorStrings`, en + ru), the icon ids (`ImageEditorIconIds`, ids of stapel-ui's default set) and test tags.
- **Model and format are stapel-image's** (`stapel.image.edit`: `ImageEdit`, the geometry, the JSON format,
  the plan). This module only edits values of it; everything a web port must agree on lives there.
- **Preview = export:** the canvas and the overlay draw the working copy through `sourceToFrame` and the
  `drawOps` list — the map and the ops the platform exporter executes (`ImageEditRenderer`, implemented by
  `stapel-image-codec`). Proven by `PreviewExportAgreementTest` (jvm): for every shared render vector the
  Compose drawing and the Java2D export both meet the probes and text boxes, and every 16 × 16 block
  outside the text agrees within a mean of 16 per channel (measured worst: 9).
- **Re-opening never flattens:** `ImageConfirmOverlay` keeps the pristine source and the edit; the editor
  always starts from the source with the edit applied, so a crop can be widened again and the file is
  encoded once, at the end.
- **Gestures** (`editorGestures`): one finger draws (pencil points every 1.5 screen px; a tap with the text
  tool opens the text dialog) or drags the crop (corner within 44 dp → resize with the opposite corner
  fixed, inside → move, else nothing); the moment a second finger lands the gesture is zoom (1–6×, about
  the fingers' centroid) and pan until every finger is up, and the stroke in progress is dropped. Each
  stroke, text, crop gesture, turn, flip and reset is one history step (`EditHistory`, 50 by default,
  the oldest forgotten).
- **Skin:** every control is a slot — `IconButton` (tools, undo / redo / reset, crop tools, back, crop and
  draw in the overlay), `Button` (done, cancel, the primary action), `Dialog` + `TextField` (text),
  `ConfirmDialog` (discard), `Banner` (marks outside the crop, export failure). Swatches and thickness
  dots are this module's (radio buttons with names). Glyphs are ids of stapel-ui's default set (`StapelIconIds`:
  pencil, arrow-up-right, line, square, type, undo, redo, rotate, flip, crop, rotate-reset); the module
  draws none of its own, so a project icon set restyles them by id.
- **Accessibility:** every control has a name (tools, colours and thicknesses as selected radio
  buttons); the canvas is named and states its mode; platform back closes the editor (asking first when
  there are changes) and then the overlay. Right to left mirrors the chrome; the picture and the
  marks are never mirrored. No animation, so reduce motion has nothing to stop. The editor pads itself
  by the safe-drawing insets; colours come from the theme's roles (the backdrop is the darker of text
  and surface, so light and dark both work).
- **Deterministic first frame:** nothing a story shows waits on an effect, a measured size in state or
  an animation: the canvas computes its viewport in the draw pass from its own size, the glyphs are
  built in code, the text measurer is synchronous.
- **Strings:** `editorString` reads the app's strings first, then this module's own copy for the active
  language, so an app that forgot `register(ImageEditorBundle)` still shows words, never keys.
- **Do not:** draw a mark outside the op list; hand the flattened result back into the editor; use a
  Material component; read the platform clock or dispatchers (the overlay's export runs on the
  renderer's injected context).
- **Not covered:** device gesture feel (the tests inject pointer events on desktop and the iOS
  simulator); glyph pixels of labels (geometry only); a hardware keyboard shortcut layer.

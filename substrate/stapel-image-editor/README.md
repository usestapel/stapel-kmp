# stapel-image-editor

A picture editor for Stapel clients, drawn through `stapel-ui`'s skin (no Material): mark up a photo
or a screenshot with a pencil, an arrow, a line, a rectangle and text in six colours and three
thicknesses; crop (free, a fixed aspect, a circle guide for avatars), turn and flip; pinch to zoom and
pan with two fingers while one finger draws; undo and redo over a bounded history. The confirm overlay
shows the picture before it is sent and opens the editor for crop or drawing. The edit is
`stapel-image`'s `ImageEdit` — one JSON format shared with the web client — and the export is the
platform codec's (`stapel-image-codec`), so the preview and the sent file are drawn from the same plan.

Coordinates: `io.github.usestapel:stapel-image-editor` (all targets).

```kotlin
// The app wires the codec once: modules(imageCodecModule()) → ImageEditRenderer.
when (val load = rememberEditablePicture(picked.source, renderer)) {
    PictureLoad.Loading -> Unit                                          // a progress indicator
    PictureLoad.Failed -> queue.add(picked.source)                       // send as it is
    is PictureLoad.Ready -> ImageConfirmOverlay(
        load.picture, renderer, primaryLabel = stapelString(Send),
        onConfirm = { edited -> queue.add(edited.image); keep(edited.original, edited.edit) },
        onCancel = ::close,
    )
}
// Avatar: options = ImageEditorOptions.Avatar (square crop, circle guide, no drawing tools).
```

Register the copy (en, ru) with the app's strings: `register(ImageEditorBundle)`.

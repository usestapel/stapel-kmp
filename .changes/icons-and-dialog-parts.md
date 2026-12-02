---
level: minor
modules: [stapel-ui, stapel-ui-material3, stapel-permissions-ui, stapel-image-editor]
---
UI substrate: the default icon set draws 29 more glyphs (message, apps, microphone, camera, image,
map-pin, users, calendar, bluetooth, activity, target, paperclip, arrow-up, play, pause, delete, pencil,
arrow-up-right, line, square, type, undo, redo, rotate-ccw, rotate-cw, rotate-reset, flip-horizontal,
flip-vertical, crop); a test fails when an id of `StapelIconIds` has no glyph. The Dialog slot takes a
hero icon (`DialogIcon`), a centred header and its actions as data (`End` row or `Stacked` full width),
in the foundation and Material 3 skins, held by the skin contract. The permission prompt uses those
parts (breaking: `PermissionIcons` and the `icons` parameters are gone, `PermissionKindIcons` maps kinds
to default-set ids); the image editor uses the shared ids (breaking: `ImageEditorIcons` is gone,
`ImageEditorIconIds` now aliases `StapelIconIds`).

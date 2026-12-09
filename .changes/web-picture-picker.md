---
level: minor
modules: [stapel-ui, stapel-image-compose, stapel-chat-ui]
---
Pictures on the web: the browser picker, drops and pastes.

- ui: `StapelImagePicker.arrivals: Flow<ArrivedImages>` (new member, default empty): pictures that arrive
  without the launcher; `ArrivedImages(pictures, via)`, `ImageArrival { Dropped, Pasted }`.
- ui (wasmJs): `BrowserImagePicker(accept = "image/*")`: the browser's file dialog behind the seam (a hidden
  `<input type="file">`, `multiple` when more than one is asked for, `cancel` answers an empty list, no
  `capture`), and while `arrivals` is collected the page's pasted and dropped files that match `accept`.
  Bytes are read at pick time; the preview is a `blob:` URL.
- image-compose: the loader reads `blob:` URLs in a page (a fetcher added on the web only).
- chat-ui: an open thread that can attach collects `arrivals` and stages dropped or pasted pictures like
  picked ones (one picture opens the preview); `ChatUiEvents.PicturesArrived` (`chat.attachment.arrived`,
  `via`, `count`).

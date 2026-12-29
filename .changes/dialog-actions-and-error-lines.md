---
level: minor
modules: [stapel-ui, stapel-result, stapel-chat-ui]
---
dialog buttons that do not fit in one row are stacked, and an error's technical line can be hidden

- Dialog actions in an `End` row whose labels do not fit (a narrow screen, large text) are drawn one under another over
  the dialog's width, the main one on top. A row that fits is drawn as before.
- A host skin whose `Button` subcomposes (`BoxWithConstraints`, `SubcomposeLayout`) throws in an `End` row: the row asks each
  button for its intrinsic width.
- `ErrorState(showDetail = false)` hides the technical line (`HTTP 502 · <request id>`) of one error;
  `LocalStapelErrorDetail provides false` around the app's content hides it everywhere. Shown by default.
- `ErrorState`: new defaulted last parameters: source-compatible, binary signatures change, recompile.
- A server fault (`error.500.internal`, `error.503.mandate_unavailable`) now says to try again in a moment, in en, ru and
  es, instead of the contract's "Something went wrong". A text the host's own catalog gives for these codes still wins
  in that language.

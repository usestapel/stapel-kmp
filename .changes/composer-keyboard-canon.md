---
level: minor
modules: [stapel-ui, stapel-chat-ui]
---
One keyboard canon for text composers that send, and an embeddable chat composer.

- ui: `ComposerKeyAction { Send, NewLine, Native }`, `composerKeyAction(key, shift, ctrl, meta, alt,
  composing, hardware, pointerLayout)`, `TextFieldValue.withLineBreak()`, `KeyEvent.isFromHardwareKeyboard()`
  (Android: device and `FLAG_SOFT_KEYBOARD`; iOS, desktop: true; web: null), `StapelKeySource` /
  `LocalStapelKeySource`, `Modifier.composerKeys(value, onValueChange, canSend, onSend)`.
- chat-ui, behaviour change: Ctrl+Enter and Cmd+Enter no longer send; they break the line at the caret, as
  Shift+Enter does. A hardware Enter (and NumPadEnter, newly handled) sends on touch layouts too (a phone
  or tablet with a keyboard); an on-screen keyboard's Enter stays a new line. Nothing is sent during an IME
  composition.
- chat-ui: `ChatComposer(text, onTextChange, onSend, modifier, canSend)`, the thread's composer for an
  app's own screen.

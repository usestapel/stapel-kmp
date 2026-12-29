---
level: minor
modules: [stapel-chat, stapel-chat-ui, stapel-app, stapel-audio-platform]
---
sending pictures and sending voice messages are two switches of the host: `ChatBrick(sendPictures = false, sendVoice = false)`

- Both are on by default: a host that passes nothing sees no change. `chatModule(sendPictures = , sendVoice = )` and
  `ChatConfig` have the same two.
- Off, there is no button and the thread presenter refuses the intent, whatever is bound; pictures and voice messages
  that arrive are still shown and played.
- **To play voice messages without the microphone:** keep `audioModule(…)` bound, pass `sendVoice = false`, and in the
  app's Android manifest add
  `<uses-permission android:name="android.permission.RECORD_AUDIO" tools:node="remove" />`. On iOS nothing prompts, the
  `NSMicrophoneUsageDescription` text stays.
- A host that replaces the bound `StapelChat` passes the switches in its own `ChatConfig` as well.
- A thread whose first load failed is titled with the conversation the list already holds; `ThreadState.conversation`
  may therefore be set while `ThreadState.shown` is false.
- `ChatConfig`, `ChatBrick`, `chatModule`: new defaulted last parameters: source-compatible, binary signatures change, recompile.
- `StapelBrick.axes` lists a brick's switches; `nav-manifest.json` carries them as `axes` (name and default).

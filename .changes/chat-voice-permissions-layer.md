---
level: minor
modules: [stapel-chat-ui]
---
Chat: the voice button asks through the app's permissions layer. With a `Permissions` in the graph
(stapel-permissions-platform's `permissionsModule()`) every press requests `ChatVoicePermission`
(`chat.voice`, microphone, essential): already allowed records at once, allowed through a prompt starts a
locked recording, a refusal is the layer's own step (settings open through the layer) and nothing starts;
the copy overrides the layer's under `stapel.permissions.chat.voice.*` (en, ru, in `ChatUiBundle`). The
thread's snackbar holds the layer's prompts. Without the layer the recorder's own flow and
`ChatBrick(onOpenSettings = …)` work as before. `ChatAudio` gains `permissions` and `voiceScenario`
(binary change of its constructor); `ChatBrick(peopleOf = …)` builds the people seam from the graph
(a profiles library bound by another brick). The reference app (`samples/shop-mobile`) now mounts the
chat brick with realtime, cdn, image codec, audio, the permissions layer and the glass skin (switch
`-Pstapel.skin=glass|material`), with a combined stand (`samples/shop-mobile/stand/stand.sh`) and a
two-person chat walk on the JVM and the iOS simulator.

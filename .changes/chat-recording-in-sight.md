---
level: patch
modules: [stapel-runtime, stapel-audio, stapel-chat, stapel-chat-ui]
---
The microphone is on only while the recording panel is in sight. Editing a message, opening a picture, a dialog or a sheet of the app's navigation over the thread, or a thread turning read-only stops a voice recording and keeps it as the voice draft, which is back in the composer after the edit. A recording that ends during an edit is no longer deleted, a voice draft no longer covers the text being edited, and a recording keeps its send button when text or pictures reach the composer. "Cancel" takes nothing back once a recording is being sent or kept, and the panel stays until the recorder has answered. A picture viewer that closed because its picture was deleted no longer blocks voice messages.

stapel-audio: a start answered while the app is in the background (a permission prompt that outlived the visit) does not open the microphone; the recording it returns has already ended, `Discarded` by `Interrupted(Background)`.

stapel-runtime: on Android an `AppLifecycle` created after the first activity had started no longer stays in `Background` once another activity (a permission prompt) has come and gone over it.

Not changed yet: leaving a conversation still deletes the recording under way and the voice draft. The next release changes that.

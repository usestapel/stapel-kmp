---
level: minor
modules: [stapel-chat, stapel-chat-ui]
---
Chat: direct conversations (stapel-chat 0.19.1). `StapelChat.openDirect(userId)`, a people picker over the app's `ChatPeopleDirectory`, links to a person (`?u=`) and to a message (`message=`), the push path `/chat/<id>`, header actions in the thread, and the `viewing` signal while a thread is on screen. Drafts are kept per conversation, a refused edit keeps its text, and the other person's read marker never moves back. Breaking: conversation, participant and message kinds are enums in the generated models, `AttachmentResponse.key` is nullable, and `SendRefusal` and `ThreadIntent` have new members.

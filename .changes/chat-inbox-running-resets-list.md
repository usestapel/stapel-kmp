---
level: patch
modules: [stapel-chat, stapel-chat-ui]
---
Chat: `ChatInbox.running` (true from a subscribing `start()` until `stop()`). `ConversationListPresenter` follows
it: when the inbox stops (a sign-out, a membership that ended) it drops the rows it holds and returns to its
empty state, even while it outlives the screen in its view-model store; it loads again when the inbox starts
again. `Refresh` and `Reconnect` start the inbox (idempotent), and showing the list in `ChatConversations`
starts it. An app ends a session's chat with the existing `chat.inbox.stop()`; nothing else to wire.

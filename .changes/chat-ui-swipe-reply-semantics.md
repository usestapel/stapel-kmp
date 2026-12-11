---
level: minor
modules: [stapel-chat-ui]
---
Chat: swipe-to-reply is reachable without the gesture. The pulled bubble box carries a "Reply" semantics
custom action (screen readers and tests; event `chat.message.reply_started` with `via=accessibility`) and the
test tag `ChatTestTags.swipeReply(messageId)`. Additive public API (`ChatTestTags.swipeReply`).

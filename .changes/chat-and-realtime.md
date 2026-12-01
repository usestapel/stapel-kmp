---
level: minor
modules: [stapel-realtime, stapel-realtime-testing, stapel-chat]
---
Realtime and chat: `stapel-realtime`, the client of the backend realtime substrate (wire envelope v1 over
a Ktor WebSocket per stream, the bearer in the handshake's `Authorization` header, resume by envelope
seq with de-duplication, heartbeat, full-jitter reconnect without an attempt budget, the close-code
dispositions with one credential refresh on 4401, `resync` as a state, named degradation);
`stapel-realtime-testing` (`FakeRealtimeServer`, `ServerFrames`); and `stapel-chat`, the chat domain
library pinned to stapel-chat 0.13.0 (generated client, the conversation list over the inbox stream,
threads anchored on `seq` with tombstone purge, a durable outbox with idempotent `client_msg_id` sends,
read/delivered markers, presence, typing, `ConversationListPresenter` and `ThreadPresenter`).

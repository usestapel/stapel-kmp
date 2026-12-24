---
level: minor
modules: [stapel-chat, stapel-chat-ui]
---
Chat: a send that failed for a reason that may pass is retried by itself, and says so.

- No answer, a timeout, a 5xx or a rate limit used to leave the bubble at "sending…" until the thread socket
  reconnected. The entry now waits (`OutboxEntry.waitingToRetry`, `attempts`, `retryAt`, `rateLimited`) and is
  sent again with the same `client_msg_id` after 5 s doubling to 60 s, at once when the network comes back, and
  as long as `Retry-After` asks after a 429. Retries run while the thread is open.
- The default bubble shows the waiting state (en, ru) with "Try again" and "Delete".
- `ChatDependencies` takes `connectivity` (`chatModule()` binds it). An app that constructs `OutboxEntry` or
  `ChatDependencies` rebuilds against the new signatures.

---
level: patch
modules: [stapel-session, stapel-network, stapel-cache]
---
A request belongs to the session it was begun under and ends with it.
- A request that waits for a credential goes out only while the session it was begun under is the current one, renewed or
  not. When another session is current by then, it is not sent and ends as `TransportFailure.Unauthenticated`, reads and
  writes alike, whatever `NetworkConfig.expectedAccount` is.
- What an app may notice, only for a request that was still waiting when the person changed: it can end as
  `Unauthenticated`, which is not transient, so nothing repeats it by itself. An open search may show its error state with
  "Try again" when the person changes at that very moment.
- cache: an entry everybody shares (`CacheScope.App`) whose read ended that way is read once more for whoever watches it.
- Unchanged: a request goes on when its own session was renewed, or could not be renewed yet. A read open to everybody
  goes out for a guest, for a visitor without a session, and for a person who signed out while it waited.

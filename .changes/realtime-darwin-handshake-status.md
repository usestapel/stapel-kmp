---
level: patch
modules: [stapel-realtime]
---
Realtime on iOS: `platformRealtimeTransport()` uses `NSURLSessionWebSocketTask` directly instead of Ktor's
Darwin engine, which reported a refused upgrade (the backend's HTTP 403 before `accept`) as a bare
`NSURLErrorBadServerResponse`. The status now reaches the client as `SocketOpen.Rejected`, so an expired or
refused credential spends one refresh and then goes live or ends `HandshakeRefused`, instead of being
retried with backoff forever. Proven against stapel-chat 0.13.0 by `stapel-chat-e2e` on the iOS simulator.

# stapel-realtime

The client of the backend realtime substrate (`stapel-realtime`, wire envelope v1) for Stapel KMP apps:
one WebSocket per stream (Ktor over OkHttp on Android and desktop, `NSURLSessionWebSocketTask` on iOS), resumable streams
(`hello{last_seq}` → `welcome` → replay → live, deduplicated by envelope seq, `resync` past the window),
ephemeral signals, the server heartbeat, reconnect with full-jitter backoff, and the close-code
dispositions. Pure library: no Compose.

Coordinates: `io.github.usestapel:stapel-realtime` (provisional group).

```kotlin
val client = RealtimeClient(
    RealtimeDependencies(platformRealtimeTransport(), session.authenticator, apiOrigins(environment), appScope, clock, Random(seed)),
)
val sub = client.subscribe("chat:conv:7", socketUrl(baseUrl, row.socketPath!!), lastSeq = { store.cursor() }) { frame ->
    store.apply(frame) // upsert by id, order by payload seq; the cursor moves after this returns
}
sub.status.collect { if (it.state == StreamState.Resync) { rehydrateOverRest(); sub.resubscribe() } }
client.state.collect { shell.render(it.connection, it.degradation) }
```

Koin: `realtimeModule()` (needs `runtimeModule()`; uses the `RequestAuthenticator` from `sessionModule()`; sockets open only at the endpoints of `networkModule(environment)`, or at `realtimeModule(origins = …)`).
Tests: `stapel-realtime-testing` (`FakeRealtimeServer`, `ServerFrames`).

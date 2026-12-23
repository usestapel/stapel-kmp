# stapel-realtime-testing

Test kit for `stapel-realtime`: `FakeRealtimeServer` (the server side of wire envelope v1 behind the
`RealtimeTransport` seam: every connect parks until the test accepts, rejects with an HTTP status, or
fails it; then the test pushes frames, closes with a code and reads what the client sent) and
`ServerFrames` (welcome, replay, replay_done, live, resync, kick, error, ping, signals).

Coordinates: `io.github.usestapel:stapel-realtime-testing` (provisional group). Test source sets only.

```kotlin
val server = FakeRealtimeServer()
val client = RealtimeClient(RealtimeDependencies(server, auth, CredentialOrigins(setOf("https://host")), backgroundScope, virtualTimeClock(), Random(1)))
client.subscribe("chat:conv:7", "wss://host.test/ws/chat/7") { frames += it }
val c = server.nextConnection().accept()
assertEquals(0, c.awaitHello())
c.push(ServerFrames.welcome("chat:conv:7", serverSeq = 0))
```

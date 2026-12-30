---
level: minor
modules: [stapel-network]
---
Network: on Android and desktop an idle connection now waits 30 s for a read and 4 s for a write
(`NetworkConfig.connections = ConnectionPolicy(keepIdle, keepIdleForWrites)`); it was 5 minutes for both, longer than common
servers keep theirs (5, 60, 65, 75 s). The first write after a pause of more than 4 s opens a new connection (TCP and TLS); a host
whose server keeps connections longer may raise either. A read that met a connection the server had closed goes again at once on a
new one, never on another connection that was idle at that moment. On desktop such a read used to end as `TransportFailure.Offline`
after one attempt: the failed attempt reported the device offline and the retry refused itself. A call now reports
"unreachable" once, when it gives up, and not at all when it only lost a kept connection.
Which calls are repeated has not changed: a write is repeated only when it was provably not sent, which now includes a
connection that broke before the request was written (inside the TLS handshake, say).
On a desktop a call without a network used to end after one attempt as `Offline`. Now a desktop whose interfaces have no address of
their own still answers `Offline` at once (Android keeps its attempts: between Wi-Fi and mobile there is no address either); otherwise (a network that swallows everything, or a VPN's address left behind) the call
makes all its attempts and ends as `Timeout` or `ConnectionFailed`: about 30 s with the default limits, not 10 s.
OkHttp no longer sends a request a second time by itself when a 503 says `Retry-After: 0`; it did so for writes too. Such a 503 now
arrives without `retryAfter`.
Recompile what calls the constructor or `copy` of `NetworkConfig`, or `platformTransport`: their JVM signatures changed, the sources need no edit.
The log (`StapelLogger`, tag `stapel.network`) names the cause of every failed attempt: the exception and its message, the
attempt's number, and whether the connection was a kept one. Info when the call goes on, Warn when it gives up.
`WireOutcome.Failure.cause` (`FailureCause`) carries it; the two-argument constructor stays. `platformTransport` takes
`connections` and `clock`; `networkModule()` passes both. iOS and the browser manage their
connections themselves. iOS keeps its behaviour: it did not lose requests to closed connections (measured on a simulator over HTTP/1.1, not on
a device).

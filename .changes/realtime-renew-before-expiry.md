---
level: minor
modules: [stapel-realtime]
---
Realtime: an open socket is renewed before its credential expires. The backend (stapel-chat 0.15.1 on
stapel-realtime 0.2.4 / stapel-core 0.100) closes an accepted socket with 4401 at the first heartbeat check
after the token's `exp` and processes no frame sent after it; the client now asks the authenticator's
single-flight refresh `RealtimeConfig.renewBeforeExpiry` (30 s, at most a quarter of the time left) before
`exp` and reconnects with the new credential and `hello{cursor}`, the stream staying `Live` through the swap.
New seam `CredentialExpiry` (`RealtimeDependencies.credentialExpiry`, a bound one in `realtimeModule()`;
default `CredentialExpiry.Jwt` reads the bearer's `exp`, `CredentialExpiry.None` turns renewal off). No
verdict or the same credential leaves the socket to the reactive 4401 path. The socket is now read by its
own coroutine, so no timer cancels a pending platform receive.

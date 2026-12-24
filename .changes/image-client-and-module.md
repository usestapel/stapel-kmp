---
level: minor
modules: [stapel-network, stapel-image-compose, stapel-app]
---
Images: `platformImageClient(pins)` (bound by `networkModule()` under `NetworkQualifiers.Images`) is a picture client with the transport's engine and certificate pins and no session. `stapelImagesModule()` (stapel-image-compose) builds the app's image loader over it; `stapelApp { modules(stapelImagesModule()) }` needs no `HttpClient` of the app's, and `StapelAppContent` provides `LocalStapelImages` from a bound `StapelImages`. `stapel-network` now exposes `ktor-client-core` as `api`.

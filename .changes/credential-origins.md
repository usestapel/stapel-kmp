---
level: minor
modules: [stapel-config, stapel-network, stapel-realtime, stapel-image-compose, stapel-audio-platform, stapel-navigation, stapel-app, stapel-chat, stapel-chat-ui, stapel-auth-ui]
---
Session credentials go to the app's own origins only, decided in one place: `CredentialOrigins` (stapel-network)
compares scheme, host and port of the parsed URL; `apiOrigins(environment, modules, extraOrigins)` is the default set.
Breaking:
- network: `apiOrigins` returns `CredentialOrigins`; `platformTransport(cookieOrigins)`, `cookieScopedTransport(origins)`
  and `WorkspaceHeaderPlugin(workspace, origins, headerName)` take one; a call cannot set `Authorization` or `Cookie`.
- image, audio: `ImageAuth(authenticator, origins)`, `AudioAuth(authenticator, origins)`, `audioModule(authOrigins)`
  replace bare host names. Another origin is fetched without credentials; an audio redirect keeps the token on the
  first URL's origin only.
- realtime: `RealtimeDependencies(origins)`, `realtimeModule(origins)`, `SocketRequest(target, bearer)`. A socket
  elsewhere is `Refused(ForeignOrigin)`; `socketUrl` refuses an absolute path (`socketUrlOrNull` for server data);
  handshake redirects are not followed.
- auth-ui: `SignInRoute` is an object without `next`. app: `stapel.link` log records name the destination id, never the
  address; navigation: `StapelNavigator.linkTarget(uri)`.
- config: `ServiceEndpoint` (so `StapelEnvironment`) refuses a base URL with userinfo, a host that ends with a dot
  or is not ASCII (write it as `xn--`), or a port that is not a number; refusals name the host, never the userinfo.
  `isLocalHost` takes IPv4 in canonical dotted decimal only (`010.0.0.1`, `127.1` are not local).
- network: a URL over 65536 characters, a host over 253 or a label over 63 gets no credentials.
  `X-Verification-Token` and `X-Closure-Token` are credential headers: a request without a credential target
  drops them.
- chat: an absolute `ChatConfig.inboxPath` throws; it is a path on the chat endpoint.
- audio: a foreign URL whose host is not ASCII (or is over the bounds above) no longer follows a relative
  redirect; the fetch fails with that 3xx status.
- image, residual: the loader turns redirect following off in Ktor on its authenticated copy of the app's
  `HttpClient`; it does not reconfigure the engine. Leave the engine's own following off: with OkHttp (a
  `preconfigured` client included) Ktor turns it off unless `engine { config { followRedirects(true) } }` turns it
  back on, so do not; an engine instance or URLSession the app builds itself must not follow redirects (for a
  preconfigured URLSession, use Ktor's `KtorNSURLSessionDelegate`).

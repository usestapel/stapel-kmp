---
level: minor
modules: [stapel-network, stapel-realtime, stapel-image-compose, stapel-audio-platform, stapel-navigation, stapel-app, stapel-chat, stapel-chat-ui, stapel-auth-ui]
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

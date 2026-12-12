---
level: minor
modules: [stapel-network, stapel-session]
---
Session: a request is bound to the session it started under. `SessionCredential` gains `session` (the session
generation; `Bearer(token, session)`, `Cookies(rotation, session)`) and `RequestAuthenticator` gains
`refresh(SessionCredential)`; the pipeline sends no attempt of a call (401 recovery, transport retry, step-up,
plug-in retry) under another session's credential and fails it as `Unauthenticated` once its session ended,
so a request of account A in flight at a sign-out and sign-in as B is never replayed with B's token. Rule 3
(same-session token rotation) is unchanged. An authenticator of an app that implements `RequestAuthenticator`
itself keeps working (the default delegates to the stamp) but gets no binding until it reads `session`.

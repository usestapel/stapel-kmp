---
level: minor
modules: [stapel-session, stapel-network, stapel-realtime, stapel-cache, stapel-audio-platform, stapel-image-compose, stapel-auth]
---
A request belongs to the session it was begun under and ends with it.
- No attempt of a request begun under a session is sent under another one: it ends as `TransportFailure.Unauthenticated`, reads
  and writes alike. What is open to a visitor goes on without the person: with bearer tokens it goes out without a credential,
  in a cookie session a read does, unless somebody else is signed in or being signed in by then. The same holds for a picture or a recording.
- The same account is the same person: a guest who becomes a member and keeps the id, or an account signed in again over its own
  session, loses no request. A visitor's request goes on after the sign-in.
- A read open to visitors that is answered 401 because the person's session has run out is sent once more without the person. Before, it
  failed as `Unauthenticated`.
- network: in a cookie session every request of a signed-in person names the account (`X-Stapel-Expected-Account`), reads and
  operations open to visitors included; sign-ins, the token refresh and the question who is signed in do not. On the page's own
  origin every service gets it without being asked; on another origin nothing changes (`ExpectedAccount.services`; the service must
  allow the header, now for reads too). `ExpectedAccount(services = mapOf("chat" to false))` and `expectedAccount = null` turn it off.
  Bearer tokens: nothing new is sent. A refusal (409 `error.409.account_mismatch`) asks who is signed in: the same account, the
  request is repeated once; anybody else or nobody, it ends.
- network: `RequestAuthenticator.callerWhenReady()` and `isSucceeded()`, with defaults. An authenticator of your own whose accounts
  change answers them.
- auth: a contact proved for the current account (`RequestCode(proveForCurrentAccount = true)`) is proved as the account signed in
  when the code was asked for, or not at all; with nobody signed in nothing is sent. "Already signed in as" names whoever the
  browser's cookies are and changes no session.
- realtime: a stream closed with 4409 (the cookies are another account's) while the session says that the account is still the same
  is opened once more. A second 4409 within a minute and before a `welcome` leaves it `Refused(Session)` until `reconnect()` or a change of the session; before,
  it was opened again and again.
- Not covered: a service with stapel-core before 0.108.0, or on another origin and not in `ExpectedAccount.services`, does not
  compare the account. There everything a page does between a change of the browser's cookies and its next look at them is carried
  out as the account of the new cookies.
- session: with cookies, a `SessionStartHook` also runs when another account is found after a session ended on this page. A page
  or an app started anew runs none: data kept for a person carries its account id, and is compared at the start.
- What an app may notice, only for a request still under way when the person changed: it can end as `Unauthenticated`, which is not
  transient, so nothing repeats it by itself. An open search may show its error state with "Try again" at that very moment.
- cache: an entry everybody shares (`CacheScope.App`) whose read ended that way is read once more for whoever watches it.
- auth, cookie sessions: `me/` is asked over the transport under `NetworkQualifiers.Bare` to say whose the cookies are. A host that fakes that
  transport in its tests must answer `me/` there.

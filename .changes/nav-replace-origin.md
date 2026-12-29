---
level: minor
modules: [stapel-navigation, stapel-navigation-compose, stapel-chat-ui]
---
a late `replace` from a screen that is no longer in front no longer lands; use `Navigator.unbound` to navigate regardless

Upgrade:

- **A host that copied the sample app:** nothing in the copied code stops working. The sample moves only through
  the app's navigator (links, sign-in, tabs), which is never dropped, and its permission and consent sheets are
  not navigation entries. What to look for is your own `navigator.replace`, `replaceAll` or `selectTab` in
  a screen, called after its dialog or sheet destination was opened or after the screen was left:
  `navigator.replace(route)` becomes `navigator.unbound.replace(route)`.
- No new required members: `Navigator.isInFront` has a default (true).
- **A tapped push (or any link) always lands** through `StapelApp.openUrl` or `navigator.open(uri)`, also asked by a
  screen under a dialog or sheet, and at a cold start. A screen that turns the push into a route itself is
  dropped while a sheet destination is over it: `navigator.navigate(route)`, `replace(route)` or
  `replaceAll(route)` becomes `navigator.open(uri)`, or `navigator.unbound.navigate(route)`;
  `navigator.tryNavigate(route)` returns false when it was not taken.
- A dialog or sheet asked for while a link waits for the session or for sign-in now opens over the link's screen
  (before, it took the link's place and the link was lost).
- The same as for `replace` holds for a screen's `replaceAll` and `selectTab`. A drop is logged and leaves
  `lastRefusal` as it was, like a dropped push.
- A screen that asks for two changes in one handler (`back()` and then `replaceAll(route)`) has left after the
  first: ask for the second with `navigator.unbound.replaceAll(route)`.
- **After sign-in or a workspace switch use `navigator.unbound`.** A screen's callback that runs then
  (`AuthSignIn(onSignedIn = …)`, a picker that navigates once the workspace has changed) asks for a screen
  that may be gone: signing in removes the sign-in entry, `StartOver` gives every tab a new one. After sign-in
  that is `onSignedIn = { navigator.unbound.replaceAll(route) }`, **only when nothing was waiting for sign-in**: a
  link or a screen that asked for it has just been opened again, and `replaceAll` closes it. What waits is
  `navigator.state.value.pendingReturn`, not null until the session appears and cleared with it, so read it before
  (stapel-auth-ui's MODULE.md, "Navigating after sign-in").
- Unchanged: the app's own navigator, links, sign-in and sign-out, `dispatch`, chrome-slot embeds, and
  `finishFlow(flow)` with a named flow.
- In two panes a list-pane screen's `replace(route)` beside an open detail replaces the detail pane's stack also
  without `twoPane = true`, whatever the route is (before, only the detail's top screen).
- `Navigator.isInFront` tells the two reasons of a false `back()` apart:
  `if (!navigator.back() && navigator.isInFront) closeApp()`. An answer that arrives while a dialog covers its
  screen can be kept until `isInFront`.
- A `Navigator` wrapper that implements each member itself has to pass `isInFront` on; the default says true.
- Chat: a direct conversation answered while a dialog covers the opening screen or the people picker opens once
  the dialog closes, and never over another screen.

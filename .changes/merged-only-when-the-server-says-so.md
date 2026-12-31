---
level: minor
modules: [stapel-auth]
---
Upgrade:

- `SessionChange.Merged` is sent only when the server reports a merge; until now it was sent whenever a guest was followed by another account. Any other sign-in after a guest is `SignedOut(guest, AccountChanged)`, then `SignedIn(next)`.
- **Move a guest's data on the device (a cart, a draft) to the account by `Merged` alone**, never because a guest's session was followed by a member's. Without it leave the data under the guest's id, or delete it.
- **With cookie sessions `Merged` is no longer sent at all** (`SessionMode.HttpOnlyCookies`, the web): a guest's data on the device is not moved there. The server's answer does not name the guest it merged, and another front end of the same origin may have replaced the guest's cookies before the request. What the server itself moves is not affected.
- **`SignedOut(guest, AccountChanged)` now comes at an ordinary sign-in of a guest**, right before `SignedIn`. An app that on `SignedOut` opens its sign-in screen, says "signed out elsewhere" (`SignOutReason.toNotice()`), resets navigation or counts sign-outs skips `SignOutReason.AccountChanged` there: somebody is signed in, and the next event says who. The reason alone does not tell a guest's sign-in from another change of account. The library's own screens go by `AuthState`, which is not `SignedOut` in between, and show nothing.
- A sign-in with a second step (TOTP) is not reported as merged, even if the server did merge: its answers do not say so. Nor is a merge whose answer was lost, or whose second step the person abandoned.
- `SignInKind.Merged` (in `SignInOutcome.Session` and `SignedIn`) is the server's word for showing; it is not a reason to move data.

Auth: `Merged.fromGuestId` is the guest that asked for the sign-in, as its session names it; a guest whose session names no account is not reported as merged. When another guest's session took its place before the answer came, nothing is reported as merged; and an account whose profile could not be read is named by its session, not by the one before it. `Promoted` compares ids without regard to letter case.

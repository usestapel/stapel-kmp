---
level: minor
modules: [stapel-session, stapel-push]
---
session, push: a sign-out made offline is told to the server by the next start too, and the phone stops getting the former person's pushes

- **If you have a `TokenVault` of your own, bind `single<OwedSignOutVaults>(SessionQualifiers.OwedSignOuts) { OwedSignOutVaults { index -> … } }`**: four
  vaults as safe as yours, apart from it, the same one for the same index in the next process. Without it a sign-out made offline is repeated only
  while the app runs, as before, and the log warns once: the platform's storage is not used beside a vault you chose instead of it.
- **If you have a `TokenRefresher` of your own, `revoke(ended, accountId)` must send `ended.refreshToken` only.** `ended.accessToken` is now a
  stand-in without a signature that only names the account (`jwtAccountId`).
- **If you build `SessionManager(…)` by hand**, pass `SessionDependencies(owedSignOuts = platformOwedSignOutVaults(platform, dispatchers))`;
  `sessionModule()` does it beside the platform's vault.
- **If your `SessionManager` wraps another by hand** (not with `by`), delegate `settleOwedSignOuts(atMost)`.
- **If you build `PushController(…)` by hand**, pass `PushDependencies(connectivity = …)`; `pushModule()` takes the bound `Connectivity`.
- **If you have a `PushStore` of your own**, store the new field `PushRecord.tokenDeletionOwed`; a record without it reads as false.
- **If you call `signingOut` yourself**: cancelling its caller no longer calls the sign-out off. While the app runs the manager finishes it; when the
  app's scope ends, the next start is signed out. Return from the block, or throw, to leave the session as it was.
- **What was wrong.** Signed out without a connection and the app closed: the server's session stayed alive until it expired. The same
  when another person signed in while a sign-out was still going on. An app closed in the middle of a sign-out could start signed in again: when its
  scope was cancelled first, and when the mark of the sign-out could not be written. The push token was not deleted without a
  network, nor later: the phone went on showing the former person's notifications.
- **Now.** The refresh token of the ended session waits in the platform's secure storage, out of backups and for revoking only, until the server
  has answered: 30 days at most, or 60 where the device was never online to ask. The same account's next sign-in cancels it; no sign-in and no start waits for it.
- **Now, a mark that cannot be written**: the tokens leave the vault before the server is asked, and the sign-out goes on with the credential in memory.
- **Now, push**: the deletion of the token is remembered and made at the next start, when the network or the app is back, and before the next person is
  registered. Until then a phone still shows what is sent to the former person: only the app itself can delete the token, and it needs a network.
- **Now, a slow deletion**: the token a late deletion takes from the next person is replaced and reported once. A vault that does not answer the deletion is
  waited for 3 s, and no longer holds up whoever signs in next.
- New: `PushRecord.tokenDeletionOwed`, `PushDependencies.connectivity`.
- New: `SessionManager.settleOwedSignOuts`, `OwedSignOutVaults`, `OWED_SIGN_OUT_SLOTS`, `platformOwedSignOutVaults`, `SessionQualifiers.OwedSignOuts`,
  `SessionQualifiers.OtherTabs` with `OtherTabs.None`, which switches off that tabs tell each other of sign-outs.

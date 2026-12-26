# stapel-gdpr-ui — seams and invariants

- **Material-free:** only `stapel-ui` wrappers and slots; Material reaches tests only.
- **Stateless screens:** `PrivacyScreen`, `ConfirmCloseDialog`, `SignInClosurePanel` take the domain presenters' state.
  `GdprScreens` is the override table.
- **Bound:** `PrivacyPage`, `ClosureOnSignIn`; for a host's own place, no brick needed.
- **The question** is a box to tick and then a button, in a dialog the page's button opened: no tap that opened it can
  confirm it, and there is no word to type, which another language or a screen reader makes hard. It is never saved: a
  restored page asks anew.
- **The sign-in screen:** the brick binds `DisabledAccountPanel` (stapel-app); the brick that owns sign-in draws it. Neither
  brick depends on the other.
- **Words:** "closure requested", "closes on", "closure cancelled". No text says that an account or its data is gone or
  states a period (`ScreensTest.noTextClaimsAnErasureOrStatesAPeriod`). The date is the server's, in the person's zone.
- **Events and test tags:** `GdprUiEvents` (no event carries data) and `GdprTestTags`.
- **Strings:** `GdprUiBundle` (en, ru), the web pair's key names with this library's own texts; `gdpr.ui.*` is its own.
- **Navigation:** `gdprNavContribution`: `account.privacy`, equal to the web manifest (`WebParityTest`).
- **Do not:** add Material; write literal user-facing text; show the server's erasure state.
- **Not here (v0):** Russian error texts (the backend's `errors.ru.json` is not generated in yet), the export, the requests of
  people without an account, the administration.

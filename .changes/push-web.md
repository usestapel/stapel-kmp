---
level: minor
modules: [stapel-push, stapel-push-testing, stapel-push-firebase, stapel-notifications-push, stapel-push-ui, stapel-pwa, stapel-web-gradle-plugin]
---
Push on the web: `stapel-push`, `stapel-push-testing`, `stapel-push-firebase` and `stapel-notifications-push`
gain the wasmJs target. `webFirebasePushProvider` mints FCM web tokens on the `stapelPwa` worker with the
app's Firebase web config and VAPID key (single flight, re-subscribes when the key changed); the Firebase web
SDK is bundled with the app by default (`FirebaseWebSdk.Bundled`, the `firebase` npm package at an exact
version, a lazily loaded chunk served from the app's origin); `FirebaseWebSdk.Url` is an opt-in that must
name an exact version. The generated worker reads FCM's payload and spends a tap's single window
interaction once: it focuses a window on the link or a controlled window and posts it the route
(`stapel.push.open`, kept 30 s in Cache Storage and asked for with `stapel.push.ready`), or opens one; the
page script (always installed with `stapelPwa`) hands the route to the app (`PushEvent.Opened` with the
checked URL) and navigates only when nothing took it. The message types are `@stapel/pwa`'s. The new
`stapel-push-ui` holds the install-then-push flow: `PushOffers` (`di.pushOffersModule(installFirst)`) and
`StapelPushOfferHost` with the install and turn-on sheets.

Breaking against the previous snapshot of this train: `PushOffers`, `PushOffer` and `OfferChoice` moved from
`stapel-push` (`stapel.push`) to `stapel-push-ui` (`stapel.push.ui`); `PushOffers` takes the `PushStore` and
`installFirst` and no longer `web`; `pushModule()` no longer binds `PushOffers` (`pushOffersModule()` does);
`stapel-push` no longer depends on `stapel-pwa`; `PushOffer.TurnOn` is new. The browser's push record moved
to one `localStorage` key, `stapel.push.record` (no browser build was released with the old keys).

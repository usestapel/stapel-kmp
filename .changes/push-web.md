---
level: minor
modules: [stapel-push, stapel-push-testing, stapel-push-firebase, stapel-notifications-push, stapel-push-ui, stapel-pwa, stapel-web-gradle-plugin]
---
Push on the web: `stapel-push`, `stapel-push-testing`, `stapel-push-firebase` and `stapel-notifications-push`
gain the wasmJs target. `webFirebasePushProvider` mints FCM web tokens on the `stapelPwa` worker with the
app's Firebase web config and VAPID key (single flight, re-subscribes when the key changed); the Firebase web
SDK is bundled with the app by default (`FirebaseWebSdk.Bundled`, the `@firebase/app` and
`@firebase/messaging` npm packages at exact versions, a lazily loaded chunk served from the app's origin); `FirebaseWebSdk.Url` is an opt-in that must
name an exact version. The generated worker reads FCM's payload and spends a tap's single window
interaction once: it focuses a window on the link or a controlled window and posts it the route
(`stapel.push.open`, kept 30 s in Cache Storage and asked for with `stapel.push.ready`), or opens one; the
page script (always installed with `stapelPwa`) hands the route to the app (`PushEvent.Opened` with the
checked URL) and navigates only when nothing took it. The message types are `@stapel/pwa`'s. The new
`stapel-push-ui` holds the install-then-push flow: `PushOffers` (`di.pushOffersModule(installFirst)`) and
`StapelPushOfferHost` with the install and turn-on sheets. Browser tabs share one push record: the
controller reads it again before every decision and writes it read-merge-write through `PushStore.update`
(new, load-then-save by default; the browser store holds the Web Lock `stapel.push.record` around it),
`PushStore.changes` (new, empty by default; the browser store emits on the `storage` event) brings another
tab's write in at once, and a tab whose session ended in another tab stops reporting until its own session
moves on or the person turns push on or off in it (an opt-out, a refusal or a new token in another tab never
stops it). `PushController.currentPermission()` (new, defaulting to the state's) reads the live permission.
`PushEvent.Opened.here` (new, false by default): the page script decides whether the window already shows
the tap's URL (the window the tap opened included), and the controller then opens nothing and still tells
the open listeners. A route at rest keeps no notification content.

Breaking against the previous snapshot of this train: `PushOffers`, `PushOffer` and `OfferChoice` moved from
`stapel-push` (`stapel.push`) to `stapel-push-ui` (`stapel.push.ui`); `PushOffers` takes the `PushStore` and
`installFirst` and no longer `web`; `pushModule()` no longer binds `PushOffers` (`pushOffersModule()` does);
`stapel-push` no longer depends on `stapel-pwa`; `PushOffer.TurnOn` is new. The browser's push record moved
to one `localStorage` key, `stapel.push.record` (no browser build was released with the old keys).
`PushEvent.Opened` and `FakePushProvider.open` take a third parameter, `here` (defaulted: source-compatible,
not binary-compatible for code compiled against the snapshot).

---
level: minor
modules: [stapel-push, stapel-push-testing, stapel-push-firebase, stapel-notifications-push, stapel-push-ui, stapel-pwa, stapel-web-gradle-plugin, stapel-navigation]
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
tab's write in at once. `PushRecord.sessionAccount` (new) is the session evidence: a sign-in writes its
account, its sign-out clears it; a tab whose account the record no longer names (signed out or switched in
another tab) stops and sends nothing, `enable()` and `disable()` included, until its own session moves on,
`resume()`, or the record names its account again; an opt-out, a refusal, a new token or a same-account sign-in in another tab never stops it, and a
registration in flight across another tab's sign-out is taken back instead of written. `StapelNavigator.open`
changes nothing when the link's screen is already on top. `PushController.currentPermission()` (new,
defaulting to the state's) reads the live permission. `PushEvent.Opened.here` (new, false by default): the
page's address matched the tap's URL; information only, the link is always opened. A route at rest keeps no
notification content.

Breaking against the previous snapshot of this train: `PushOffers`, `PushOffer` and `OfferChoice` moved from
`stapel-push` (`stapel.push`) to `stapel-push-ui` (`stapel.push.ui`); `PushOffers` takes the `PushStore` and
`installFirst` and no longer `web`; `pushModule()` no longer binds `PushOffers` (`pushOffersModule()` does);
`stapel-push` no longer depends on `stapel-pwa`; `PushOffer.TurnOn` is new. The browser's push record moved
to one `localStorage` key, `stapel.push.record` (no browser build was released with the old keys).
`PushEvent.Opened` and `FakePushProvider.open` take a third parameter, `here`, and `PushRecord` a ninth,
`sessionAccount` (defaulted: source-compatible, not binary-compatible for code compiled against the snapshot).

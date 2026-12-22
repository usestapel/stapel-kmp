---
level: minor
modules: [stapel-push, stapel-push-testing, stapel-push-firebase, stapel-notifications-push, stapel-push-ui, stapel-pwa, stapel-web-gradle-plugin]
---
Push on the web: `stapel-push`, `stapel-push-testing`, `stapel-push-firebase` and `stapel-notifications-push`
gain the wasmJs target. `webFirebasePushProvider` mints FCM web tokens on the `stapelPwa` worker with the
app's Firebase web config and VAPID key (single flight, re-subscribes when the key changed; the SDK behind
`FirebaseWebSdk`). The generated worker reads FCM's payload (`fcmOptions.link` stands in for a missing
`data.url`), and a tap focuses an app window and routes in the app, else navigates it, else opens one.
`PushOffers` (stapel-push) and `StapelPushOfferHost` (new `stapel-push-ui`) are the install-then-push flow.

---
level: minor
modules: [stapel-i18n, stapel-config, stapel-app, stapel-profiles, stapel-profiles-ui]
---
Supported locales bind: `StapelStringsBuilder.supportedLocales` (and `supportedLocaleOf`, `isSupportedLocale`)
resolve every locale into the app's set, `stapelApp` passes `StapelEnvironment.supportedLocales` to the
strings, the profiles brick never switches the app to a language outside the set and, with one supported
locale, follows no profile language and lists no language section; the language screen offers only shipped
languages. `StapelEnvironment.supportedLocales` defaults to empty (any locale) instead of `["en"]`.

# stapel-permissions-ui

Draws `stapel-permissions`' prompt. `StapelPermissionsHost`, placed once near the app root inside the
theme, renders the prompt due now through the skin's Dialog slot — a bottom sheet on a phone (stacked
full-width buttons), a centred modal otherwise (footer buttons) — with the kind's icon, a title, the
rationale and the step's two buttons. Default copy for every predefined kind in English and Russian
(`PermissionsUiBundle`); an app overrides per scenario by key. No Material.

Coordinates: `io.github.usestapel:stapel-permissions-ui` (all targets).

```kotlin
@Composable
fun AppRoot(permissions: Permissions, snackbar: SnackbarState) {
    StapelTheme(skin = Material3Skin) {
        AppContent()
        HoldPermissionPrompts(permissions, active = snackbar.visible)   // a toast holds the prompt back
        StapelPermissionsHost(permissions)
    }
}
// Strings: StapelStrings { register(CoreUiBundle); register(PermissionsUiBundle); override("en", mapOf(
//     "stapel.permissions.chat.voice.ask.rationale" to "Hold the button to record a voice message.")) }
// with PermissionScenario(..., texts = PromptTexts.keys("chat.voice")).
```

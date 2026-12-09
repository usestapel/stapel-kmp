package stapel.tools.lint.rules

import dev.detekt.api.Config

/**
 * `StapelRawStorage` (twin of `stapel/no-raw-storage`): persistent key-value and secret storage lives in
 * the modules that own a store (the locale preference and installation id in `stapel-runtime` /
 * `stapel-session`, the token vault, the push and permission stores, `stapel-cache`). A direct
 * `NSUserDefaults`, `SharedPreferences`, DataStore, `java.util.prefs` or Keychain call elsewhere is
 * data nobody wipes on sign-out and nobody encrypts.
 */
public class StapelRawStorage(config: Config) : SeamRule(
    config,
    "Direct platform storage outside the store seams.",
    defaultImports = listOf(
        "platform.Foundation.NSUserDefaults", "platform.Foundation.NSUbiquitousKeyValueStore", "android.content.SharedPreferences",
        "androidx.datastore", "java.util.prefs", "com.russhwolf.settings", "platform.Security.SecItemAdd",
        "platform.Security.SecItemCopyMatching", "platform.Security.SecItemUpdate", "platform.Security.SecItemDelete",
    ),
    defaultCalls = listOf("getSharedPreferences", "SecItemAdd", "SecItemCopyMatching", "SecItemUpdate", "SecItemDelete", "preferencesDataStore"),
    defaultReferences = listOf("NSUserDefaults", "NSUbiquitousKeyValueStore", "SharedPreferences"),
) {
    override val fix: String = "Persist through a store seam (stapel-cache for data, the session's TokenVault for secrets, " +
        "the owning substrate's store for a preference): it is wiped on sign-out where it must be."
}

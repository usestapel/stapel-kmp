package stapel.profiles.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import stapel.profiles.model.ProfileUpdate
import stapel.profiles.repo.MyProfileRepository
import stapel.result.state.Resource
import stapel.ui.ThemePreference
import stapel.ui.ThemePreferenceStore
import stapel.profiles.model.ThemePreference as ProfileTheme

/**
 * The app's theme preference as the signed-in person's profile holds it (`theme`): what the settings
 * screen's theme switch stores is what the app draws in. Bound by the profiles brick as the graph's
 * [ThemePreferenceStore]; the app's theme reads it with `rememberThemeMode(store)`.
 *
 * Follows the profile from the cache (a change stored from any screen or device arrives with the next
 * read); [set] applies at once and stores it with `PATCH /me`. Signed out, or before the first read,
 * it keeps the last preference (System at start). A theme value this client does not know is System.
 *
 * @param me the own profile.
 * @param scope where the profile is followed (the app's scope).
 */
public class ProfileThemePreferenceStore(private val me: MyProfileRepository, scope: CoroutineScope) : ThemePreferenceStore {
    private val state = MutableStateFlow(ThemePreference.System)

    /** The profile's theme as last read or set; System until the first read. */
    override val preference: StateFlow<ThemePreference> = state.asStateFlow()

    init {
        scope.launch {
            me.me().collect { r -> if (r is Resource.Ready) state.value = r.data.theme.toUi() }
        }
    }

    /** Applies [preference] at once and stores it in the profile with `PATCH /me`. */
    override suspend fun set(preference: ThemePreference) {
        state.value = preference
        me.update(ProfileUpdate(theme = preference.toProfile()))
    }
}

/** The profile's theme as the UI's preference. */
public fun ProfileTheme.toUi(): ThemePreference = when (this) {
    ProfileTheme.Light -> ThemePreference.Light
    ProfileTheme.Dark -> ThemePreference.Dark
    else -> ThemePreference.System
}

/** The UI's preference as the profile's theme. */
public fun ThemePreference.toProfile(): ProfileTheme = when (this) {
    ThemePreference.Light -> ProfileTheme.Light
    ThemePreference.Dark -> ProfileTheme.Dark
    ThemePreference.System -> ProfileTheme.System
}

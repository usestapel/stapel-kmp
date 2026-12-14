@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.profiles.ui

import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.profiles.StapelProfiles
import stapel.profiles.api.ProfilesApiClient
import stapel.profiles.api.model.ProfileResponse
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.testing.virtualTimeClock
import stapel.ui.ThemePreference
import stapel.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals

/** The app's theme is the profile's: the settings switch (a `PATCH /me` through the cache) is what the app draws. */
class ProfileThemeTest {
    private fun me(theme: String) = ProfileResponse(
        userId = "u1", displayName = "Ada", theme = theme, avatarSource = "file", avatar = null, avatarImage = null,
        locationId = null, locationDisplayNameNarrow = "", locationDisplayNameBroad = "", appLanguage = null,
        understands = emptyList(), useDeviceLanguage = true, autoDetectedLanguage = "", autoTranslateContent = false,
        emailMessages = true, emailSystem = true, pushMessages = true, pushSystem = true, essentialCookiesAccepted = false,
        initialSetupPassed = true, followersCount = 0, followingCount = 0, createdAt = "2026-01-02T03:04:05Z", updatedAt = "2026-01-02T03:04:05Z",
    )

    @Test
    fun theStoreFollowsTheProfileAndStoresAChoice() = runTest {
        val transport = FakeApiTransport()
        val cache = StapelCache(StapelCacheConfig(json = WireJson, scope = backgroundScope, clock = virtualTimeClock()))
        val profiles = StapelProfiles(ProfilesApiClient(transport), cache, viewer = { "u1" })
        transport.on("get_my_profile") { FakeAnswer.Value(me("dark")) }
        cache.setAccount("u1")
        val store = ProfileThemePreferenceStore(profiles.me, backgroundScope)
        runCurrent()
        assertEquals(ThemePreference.Dark, store.preference.value, "the profile's theme")
        // The settings screen stores through the profile (PATCH /me): the store follows without being called.
        transport.on("update_my_profile") { FakeAnswer.Value(me("light")) }
        profiles.me.update(stapel.profiles.model.ProfileUpdate(theme = stapel.profiles.model.ThemePreference.Light))
        runCurrent()
        assertEquals(ThemePreference.Light, store.preference.value)
        // A choice made through the store applies at once and is stored.
        transport.on("update_my_profile") { FakeAnswer.Value(me("system")) }
        store.set(ThemePreference.System)
        runCurrent()
        assertEquals(ThemePreference.System, store.preference.value)
        assertEquals(2, transport.calls.count { it.first == "update_my_profile" })
    }
}

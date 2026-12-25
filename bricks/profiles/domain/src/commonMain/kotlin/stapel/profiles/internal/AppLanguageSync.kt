package stapel.profiles.internal

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import stapel.i18n.isSupportedLocale
import stapel.profiles.model.MyProfile
import stapel.profiles.model.ProfileUpdate
import stapel.profiles.repo.MyProfileRepository
import stapel.result.StapelResult
import stapel.result.state.Origin
import stapel.result.state.Resource
import stapel.result.text.LocaleTag
import stapel.runtime.LocalePreference
import stapel.runtime.LocaleProvider
import stapel.runtime.NoopLogger
import stapel.runtime.StapelLogger
import stapel.runtime.warn
import stapel.session.SessionState
import stapel.wire.CallAccount

/**
 * Keeps the app's locale on the signed-in person's app language (`app_language` /
 * `use_device_language` of their profile): a choice in the language screen switches the app at once
 * (the `PATCH` answer reaches the cache, this follows it), and after a restart the stored profile — the
 * durable cache's first paint, then the server's — puts the app back in that language. "Follow the
 * device" hands the locale back to the device.
 *
 * Merge with the device's signed-out choice ([LocalePreference]):
 * - signed in, a language set in the profile wins (it is what the app shows);
 * - a profile without a language (`app_language` null), read from the server, is seeded once per sign-in
 *   with the signed-out choice (`PATCH app_language, use_device_language=false`), and the app stays in
 *   that language meanwhile; a refused seed is logged and the app keeps the choice for the session;
 * - signed out again after a profile language was applied, the signed-out choice applies (or the
 *   device's language when there is none). The profile never writes the signed-out choice.
 *
 * The app's strings and layout direction follow [LocaleProvider] (`stapelApp` wires that); this class
 * only decides the in-app choice ([LocaleProvider.setAppLocale]).
 *
 * The app's [supported] locales bind it: a profile language outside them changes nothing (the app keeps
 * its locale, the profile is not rewritten), a signed-out choice outside them is neither applied nor
 * seeded, and with a single supported locale the class does nothing at all — the app has one language.
 *
 * @param me the own profile.
 * @param session the session state (the profile is read only while signed in).
 * @param locale the app's locale provider.
 * @param preference the device's signed-out choice, or null when the app binds none.
 * @param scope the app scope.
 * @param logger where a refused seed is reported.
 * @param supported the locales the app ships (`StapelEnvironment.supportedLocales`); empty = any.
 */
internal class AppLanguageSync(
    private val me: MyProfileRepository,
    session: StateFlow<SessionState>,
    private val locale: LocaleProvider,
    private val preference: LocalePreference?,
    private val scope: CoroutineScope,
    private val logger: StapelLogger = NoopLogger,
    private val supported: List<String> = emptyList(),
) : AutoCloseable {
    private var appliedFromProfile = false
    private var seeded = false

    /** The account whose profile is being followed. */
    private var account: String? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    private val job: Job = if (supported.size == 1) Job() else scope.launch {
        session.map { it as? SessionState.Authenticated }.distinctUntilChanged()
            .flatMapLatest { signedIn ->
                seeded = false
                account = signedIn?.accountId
                if (signedIn != null) {
                    me.me()
                } else {
                    leaveAccount()
                    emptyFlow()
                }
            }
            .collect { if (it is Resource.Ready) apply(it.data, fromServer = it.freshness.origin == Origin.Network) }
    }

    private fun apply(profile: MyProfile, fromServer: Boolean) {
        val chosen = chosen()
        val own = profile.appLanguage?.code?.takeIf { it.isNotBlank() }
        if (own != null && !profile.useDeviceLanguage && !isSupportedLocale(own, supported)) return
        val code: LocaleTag? = when {
            own != null -> if (profile.useDeviceLanguage) null else LocaleTag(own)
            chosen != null -> {
                if (fromServer && !seeded) seed(chosen)
                chosen
            }
            else -> null
        }
        appliedFromProfile = true
        locale.setAppLocale(code)
    }

    private fun seed(chosen: LocaleTag) {
        seeded = true
        // Asked for this account's profile: never written into the next one's.
        scope.launch(CallAccount(account)) {
            val r = me.update(ProfileUpdate(appLanguage = chosen.value, useDeviceLanguage = false))
            if (r is StapelResult.Err) logger.warn(TAG) { "the profile's language was not seeded with ${chosen.value}: ${r.error.code.value}" }
        }
    }

    private fun leaveAccount() {
        if (!appliedFromProfile) return
        appliedFromProfile = false
        locale.setAppLocale(chosen())
    }

    /** The signed-out choice, when the app ships its language. */
    private fun chosen(): LocaleTag? = preference?.chosen?.value?.takeIf { isSupportedLocale(it.value, supported) }

    /** Stops following the profile; the current locale stays. */
    override fun close() {
        job.cancel()
    }

    private companion object {
        const val TAG = "stapel.profiles"
    }
}

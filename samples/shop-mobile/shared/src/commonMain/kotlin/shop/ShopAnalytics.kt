package shop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.koin.core.Koin
import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.analytics.AnalyticsControl
import stapel.analytics.AnalyticsOptions
import stapel.analytics.AnalyticsSink
import stapel.analytics.Consent
import stapel.analytics.ConsentDefault
import stapel.analytics.ConsentState
import stapel.analytics.LogSink
import stapel.analytics.di.analyticsModule
import stapel.analytics.sha256Hex
import stapel.app.di.StapelApp
import stapel.di.StapelQualifiers
import stapel.di.contribute
import stapel.runtime.Analytics
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.ui.StapelButton
import stapel.ui.StapelText
import stapel.ui.stapelString

/**
 * The app's analytics: the stapel-analytics hub with opt-in consent and the bricks' generated event
 * registries, and the log sink (`stapel.analytics event <kind> <name>` markers; what CI asserts).
 * A vendor provider is one more module here: [vendorAnalyticsModules] (README "Firebase").
 */
fun shopAnalyticsModules(): List<Module> = listOf(
    analyticsModule(AnalyticsOptions(consentDefault = ConsentDefault.OptIn, registry = SHOP_EVENT_REGISTRY)),
    module { contribute<AnalyticsSink>("analytics.log") { LogSink(get()) } },
) + vendorAnalyticsModules()

/** Vendor providers of this platform build: none by default; Firebase on Android with `-Pshop.firebase=true`. */
internal expect fun vendorAnalyticsModules(): List<Module>

/**
 * Identifies the signed-in account to analytics: `identify(sha256Hex(accountId))` on sign-in,
 * `identify(null)` (every sink resets) when the session ends. The hub never sees the raw id.
 */
fun bindAnalyticsIdentity(app: StapelApp) {
    val analytics = app.koin.getOrNull<Analytics>() ?: return
    val sessions = app.koin.get<SessionManager>()
    app.koin.get<CoroutineScope>(StapelQualifiers.AppScope).launch {
        var last: String? = null
        sessions.state.collect { s ->
            val account = (s as? SessionState.Authenticated)?.accountId
            if (s is SessionState.Initializing || account == last) return@collect
            last = account
            analytics.identify(account?.let(::sha256Hex))
        }
    }
}

/**
 * The consent sheet (ruling K9: in the app until a GDPR UI pair exists): shown while the answer is
 * pending, two buttons, the choice persisted per installation by the hub. Nothing leaves the device
 * before "Allow".
 */
@Composable
fun AnalyticsConsentSheet(koin: Koin) {
    val control = remember(koin) { koin.getOrNull<AnalyticsControl>() } ?: return
    val consent by control.consent.collectAsState()
    if (consent.analytics != ConsentState.Pending) return
    val scope = rememberCoroutineScope()
    StapelText(stapelString(ShopText.ConsentQuestion), Modifier.testTag("shop.consent"))
    StapelButton(
        stapelString(ShopText.ConsentAllow), { scope.launch { control.setConsent(Consent(ConsentState.Granted)) } }, testTag = "shop.consent.allow",
        event = ShopEvents.ConsentAnswered.with("choice" to "allow"),
    )
    StapelButton(
        stapelString(ShopText.ConsentDecline), { scope.launch { control.setConsent(Consent(ConsentState.Denied)) } }, testTag = "shop.consent.decline",
        event = ShopEvents.ConsentAnswered.with("choice" to "decline"),
    )
}

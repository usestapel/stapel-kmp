package stapel.gdpr.ui.di

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import kotlinx.datetime.IllegalTimeZoneException
import kotlinx.datetime.TimeZone
import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.app.di.BrickContext
import stapel.app.di.DisabledAccountPanel
import stapel.app.di.StapelBrick
import stapel.gdpr.AccountClosure
import stapel.gdpr.ClosureOptions
import stapel.gdpr.di.gdprModule
import stapel.gdpr.ui.ClosureOnSignIn
import stapel.gdpr.ui.DefaultGdprScreens
import stapel.gdpr.ui.GdprPresenterFactory
import stapel.gdpr.ui.GdprScreens
import stapel.gdpr.ui.GdprUiBundle
import stapel.gdpr.ui.LocalGdprScreens
import stapel.gdpr.ui.LocalGdprTimeZone
import stapel.gdpr.ui.PrivacyPage
import stapel.gdpr.ui.gdprErrorCatalogs
import stapel.gdpr.ui.gdprNavContribution
import stapel.gdpr.ui.generated.StapelBuildInfo
import stapel.i18n.I18nBundle
import stapel.mvi.compose.PresenterFactory
import stapel.navigation.compose.NavContribution
import stapel.result.text.ErrorCatalog
import stapel.runtime.TimeZoneProvider
import stapel.session.SignInIdentifier

/**
 * The gdpr brick, for `stapelApp { bricks(AuthBrick(), GdprBrick()) }`: the privacy page in the account section, where
 * the person closes the account, and the closure on the sign-in screen, where they cancel it. An app that does not
 * install it closes no accounts. Whether it can here is [AccountClosure.availability].
 *
 * @param closure where the calls go, who cancels, and the app's own "confirm it is you".
 * @param screens the screen table (replace single screens by delegation to [DefaultGdprScreens]).
 */
public class GdprBrick(
    private val closure: ClosureOptions = ClosureOptions(),
    private val screens: GdprScreens = DefaultGdprScreens,
) : StapelBrick {
    /** `gdpr`, the backend library key. */
    override val key: String = "gdpr"

    /** [GdprUiBundle] (en, ru). */
    override val strings: List<I18nBundle> = listOf(GdprUiBundle)

    /** The contract's English texts ([gdprErrorCatalogs]). */
    override val errorCatalogs: List<ErrorCatalog> = gdprErrorCatalogs()

    /** `gdprModule(closure)` and the [DisabledAccountPanel] the sign-in screen draws. */
    override fun modules(): List<Module> = listOf(
        gdprModule(closure),
        module { single<DisabledAccountPanel> { Panel(get(), get(), screens) } },
    )

    /** `account.privacy` over the app's [AccountClosure]. */
    override fun navigation(context: BrickContext): NavContribution = gdprNavContribution(StapelBuildInfo.VERSION) {
        val closure = remember(context) { context.koin.get<AccountClosure>() }
        Provided(remember(context) { context.koin.get<TimeZoneProvider>() }, screens) { PrivacyPage(closure) }
    }

    /** [GdprPresenterFactory] over the app's [AccountClosure], chained before [next]. */
    override fun presenters(context: BrickContext, next: PresenterFactory): PresenterFactory =
        GdprPresenterFactory(context.koin.get<AccountClosure>(), next)
}

private class Panel(private val closure: AccountClosure, private val zones: TimeZoneProvider, private val screens: GdprScreens) : DisabledAccountPanel {
    @Composable
    override fun Content(refused: SignInIdentifier?, onResolved: () -> Unit) {
        Provided(zones, screens) { ClosureOnSignIn(closure, refused, onResolved) }
    }
}

@Composable
private fun Provided(zones: TimeZoneProvider, screens: GdprScreens, content: @Composable () -> Unit) {
    val id by zones.timeZoneId.collectAsState()
    val zone = remember(id) {
        try {
            TimeZone.of(id)
        } catch (_: IllegalTimeZoneException) {
            TimeZone.UTC
        }
    }
    CompositionLocalProvider(LocalGdprScreens provides screens, LocalGdprTimeZone provides zone, content = content)
}

package stapel.push.ui.di

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.plus
import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.di.StapelQualifiers
import stapel.push.PushController
import stapel.push.PushOfferStore
import stapel.push.PushRationale
import stapel.push.PushStore
import stapel.push.ui.PushOffers
import stapel.push.ui.installFirstByDefault
import stapel.pwa.StapelPwa
import stapel.pwa.platformPwa
import stapel.runtime.StapelDispatchers
import stapel.session.SessionManager
import kotlin.time.Clock

/**
 * Binds [PushOffers], the install-then-push flow [stapel.push.ui.StapelPushOfferHost] draws, next to
 * `pushModule()` (its [PushController], [PushStore] and [PushOfferStore]): the page's [StapelPwa] when one
 * is bound, else `platformPwa()`; a push offer only with a bound [PushRationale].
 *
 * @param installFirst offer installing the web app before push where the browser can install it; by
 *   default only in an Android browser. Pass false when the app offers its native build instead (a person
 *   with both would get every push twice).
 */
public fun pushOffersModule(installFirst: Boolean = installFirstByDefault()): Module = module {
    single<PushOffers> {
        PushOffers(
            controller = get<PushController>(),
            pwa = getOrNull<StapelPwa>() ?: platformPwa(),
            sessions = get<SessionManager>(),
            store = get<PushOfferStore>(),
            pushStore = get<PushStore>(),
            clock = get<Clock>(),
            // On the main dispatcher: the step shows the app's rationale and the browser's dialogs.
            scope = get<CoroutineScope>(StapelQualifiers.AppScope) + get<StapelDispatchers>().main,
            rationaleBound = getOrNull<PushRationale>() != null,
            installFirst = installFirst,
        )
    }
}

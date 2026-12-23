package shop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import coil3.ImageLoader
import org.koin.core.module.Module
import org.koin.dsl.module
import shop.generated.APP_BASE_URLS
import shop.generated.APP_ENVIRONMENT
import shop.generated.APP_POSTURE
import shop.orders.api.OrdersApi
import shop.orders.api.OrdersApiClient
import stapel.app.di.BrickContext
import stapel.app.di.StapelApp
import stapel.app.di.StapelAppBuilder
import stapel.app.di.StapelAppContent
import stapel.app.di.stapelApp
import stapel.audio.platform.di.audioModule
import stapel.auth.ui.di.AuthBrick
import stapel.cdn.di.cdnModule
import stapel.profiles.ui.AvatarPicker
import stapel.profiles.ui.di.ProfilesBrick
import stapel.config.StapelEnvironment
import stapel.config.platformClientInfo
import stapel.i18n.I18nBundle
import stapel.i18n.StringKey
import stapel.image.compose.ProvideStapelImages
import stapel.navigation.DeepLinkConfig
import stapel.navigation.DestinationId
import stapel.navigation.NavIcons
import stapel.navigation.Placement
import stapel.navigation.PathCodec
import stapel.navigation.Route
import stapel.navigation.RouteAddress
import stapel.navigation.compose.NavContribution
import stapel.navigation.compose.WebHistory
import stapel.navigation.compose.navContribution
import stapel.pwa.PwaInstall
import stapel.pwa.PwaUpdate
import stapel.pwa.platformPwa
import stapel.result.StapelResult
import stapel.runtime.PlatformContext
import stapel.ui.StapelButton
import stapel.ui.StapelPage
import stapel.ui.StapelScreenTitle
import stapel.ui.StapelText
import stapel.ui.stapelString
import androidx.compose.runtime.CompositionLocalProvider
import stapel.chat.ui.di.ChatBrick
import stapel.image.codec.di.imageCodecModule
import stapel.permissions.Permissions
import stapel.ui.LocalStapelImagePicker
import stapel.ui.StapelImagePicker
import stapel.wire.ApiTransport

/** The shop's own home (a member screen). */
@Serializable
data object ShopHomeRoute : Route

/** One order, `/app/orders/<id>`. */
@Serializable
data class OrderRoute(val orderId: String) : Route

/** The customer's orders, in the account section (which the account control in the top bar opens). */
@Serializable
data object MyOrdersRoute : Route

/**
 * The shop's own UI strings, plus the label of the account section (`app.nav.account`, stapel-navigation's
 * container root) that no library bundle carries yet.
 */
private val ShopStrings = I18nBundle(
    "shop",
    mapOf(
        "en" to {
            mapOf(
                "shop.nav.home" to "Home", "shop.nav.order" to "Order", "shop.nav.my_orders" to "My orders", "app.nav.account" to "Account",
                ShopText.ConsentQuestion.key to "Help us improve the shop with anonymous usage analytics?",
                ShopText.ConsentAllow.key to "Allow", ShopText.ConsentDecline.key to "Decline",
                ShopText.LoadOrders.key to "Load orders", ShopText.OrdersCount.key to "{count} orders",
                ShopText.OrdersUnavailable.key to "Orders unavailable: {code}",
                ShopText.PushState.key to "Notifications: {permission} / {registration}",
                ShopText.PushEnable.key to "Turn on notifications",
            )
        },
        "ru" to {
            mapOf(
                "shop.nav.home" to "Главная", "shop.nav.order" to "Заказ", "shop.nav.my_orders" to "Мои заказы", "app.nav.account" to "Аккаунт",
                ShopText.ConsentQuestion.key to "Поможете улучшить магазин анонимной статистикой использования?",
                ShopText.ConsentAllow.key to "Разрешить", ShopText.ConsentDecline.key to "Отказаться",
                ShopText.LoadOrders.key to "Загрузить заказы", ShopText.OrdersCount.key to "Заказов: {count}",
                ShopText.OrdersUnavailable.key to "Заказы недоступны: {code}",
                ShopText.PushState.key to "Уведомления: {permission} / {registration}",
                ShopText.PushEnable.key to "Включить уведомления",
            )
        },
    ),
)

/** Keys of the shop's own strings (values in the shop bundle). */
internal object ShopText {
    val ConsentQuestion = StringKey("shop.consent.question")
    val ConsentAllow = StringKey("shop.consent.allow")
    val ConsentDecline = StringKey("shop.consent.decline")
    val LoadOrders = StringKey("shop.home.load_orders")
    val OrdersCount = StringKey("shop.home.orders_count")
    val OrdersUnavailable = StringKey("shop.home.orders_unavailable")
    val PushState = StringKey("shop.home.push_state")
    val PushEnable = StringKey("shop.home.push_enable")
    val Install = StringKey("shop.home.install")
    val InstallOnIos = StringKey("shop.home.install_ios")
    val UpdateReady = StringKey("shop.home.update_ready")
}

/**
 * The whole app, assembled once per process: the substrate, the auth, profiles and chat bricks, the
 * app's own screens and its own `orders` backend client, the theme from `stapel.theme.json` in the skin
 * the build picked ([SHOP_SKIN]), the permissions layer with its host at the root.
 *
 * Chat wiring, as a generated app has it: `ChatBrick` (its realtime client included) with the profiles
 * brick naming the people and filling the people picker (following and followers); `cdnModule()` uploads pictures and voice messages (and the avatar);
 * `imageCodecModule()` downscales pictures before upload and renders the picture editor's edits;
 * `audioModule()` records and plays voice messages (bearer only to the app's media host); the platform
 * picture picker is the app's ([ShopApp]'s `picker`).
 *
 * @param target `android` | `ios` | `desktop` | `web`: picks the base URL of the environment.
 * @param baseUrl overrides the environment's base URL (tests, a stand on another port).
 * @param avatarPicker the platform's picture picker for the profile avatar (the one wiring point of the
 *   upload); null = the settings screen offers no avatar change.
 * @param pushProvider the platform's push provider module (`firebasePushModule(...)`): push through
 *   stapel-push with the notifications brick's registry; taps open their deep link. Null = no push.
 */
fun createShopApp(
    platform: PlatformContext,
    target: String,
    baseUrl: String? = null,
    avatarPicker: AvatarPicker? = null,
    pushProvider: Module? = null,
    configure: StapelAppBuilder.() -> Unit = {},
): StapelApp {
    val environment = StapelEnvironment.single(
        name = APP_ENVIRONMENT,
        baseUrl = baseUrl ?: APP_BASE_URLS.getValue(target),
        posture = APP_POSTURE,
        client = platformClientInfo(appId = "io.github.usestapel.sample.shop", appVersion = "0.1.0", build = "1"),
    )
    var graph: StapelApp? = null
    val permissions by lazy { graph?.koin?.getOrNull<Permissions>() }
    return stapelApp(platform) {
    environment(environment)
    bricks(AuthBrick(), ProfilesBrick(picker = avatarPicker), ChatBrick(peopleOf = ::profilesChatPeople, directoryOf = ::profilesChatDirectory))
    screens(::shopScreens)
    // stapel-cdn as the app's media uploader: the profiles avatar, the chat's pictures and voice messages.
    modules(cdnModule(), module { single<OrdersApi> { OrdersApiClient(get<ApiTransport>()) } })
    // Pictures: Full HD downscale before upload and the editor's renderer; voice: the recorder and players
    // (downloads carry the bearer only to the media host; a voice message's `href` is the chat module's
    // host-relative link, resolved against its endpoint); the permissions layer with the app's kinds.
    val mediaHost = environment.endpoint("cdn").host
    val chat = environment.endpoint("chat")
    modules(imageCodecModule(), shopPermissionsModule())
    val authHosts = setOfNotNull(mediaHost, chat.host, environment.defaultEndpoint?.host)
    modules(audioModule(authHosts = authHosts, baseUrl = chat.baseUrl))
    modules(*deviceModules(pushProvider).toTypedArray())
    modules(*shopAnalyticsModules().toTypedArray())
    // Images: one Coil loader through stapel-image-compose, bearer only for the app's host, caches go with the session.
    modules(shopImagesModule(platform))
    navigation(
        home = DestinationId("shop.home"),
        deepLinks = DeepLinkConfig(schemes = setOf("shopmobile"), hosts = setOf("shop.example.com")),
        // In the browser the address follows the screens (`#/login`, `#/home`); ignored on the devices.
        webHistory = WebHistory(),
    )
    theme(shopTheme { permissions })
    strings { register(ShopStrings) }
    configure()
}.also { app ->
    graph = app
    bindAnalyticsIdentity(app)
    bindShopPermissions(app)
    bindDevice(app)
}
}

/** The home screen's title. */
const val SHOP_HOME_TITLE: String = "Shop"

/**
 * The app UI, with the app's image loader behind every `StapelAvatar` / `StapelAsyncImage` and the
 * platform picture picker ([platformImagePicker]: Android Photo Picker, iOS PHPicker, a desktop file
 * dialog) behind every attach button.
 */
@Composable
fun ShopApp(app: StapelApp, picker: StapelImagePicker = platformImagePicker()) {
    ProvideStapelImages(app.koin.get<ImageLoader>()) {
        CompositionLocalProvider(LocalStapelImagePicker provides picker) { StapelAppContent(app) }
    }
}

/** The shop's own destinations, with the web ids and paths the composition plans. */
fun shopScreens(context: BrickContext): NavContribution = navContribution("app:shop-mobile", "0.1.0") {
    destination<ShopHomeRoute>(
        id = "shop.home", path = "home", labelKey = "shop.nav.home", icon = NavIcons.Home,
        codec = PathCodec.constant(ShopHomeRoute), requiresAuth = true, order = 0,
    ) { HomeScreen(context) }
    destination<OrderRoute>(
        id = "shop.order", path = "orders/:orderId", labelKey = "shop.nav.order", icon = NavIcons.Cart,
        codec = PathCodec(parse = { params, _ -> OrderRoute(params.getValue("orderId")) }, format = { r -> RouteAddress(path = mapOf("orderId" to r.orderId)) }),
        requiresAuth = true, menuVisibleDefault = false, order = 1,
    ) { route -> StapelPage(Modifier.testTag("shop.order")) { StapelScreenTitle("Order ${route.orderId}") } }
    // A child of the container's account section: with it the section exists, and the top bar's account
    // control offers "Account" (without the section it offers sign-out only).
    destination<MyOrdersRoute>(
        id = "shop.my_orders", path = "orders", labelKey = "shop.nav.my_orders", icon = NavIcons.Cart,
        codec = PathCodec.constant(MyOrdersRoute), placement = Placement.Submenu(DestinationId("account.root")),
        requiresAuth = true, order = 2,
    ) { StapelPage(Modifier.testTag("shop.my_orders")) { StapelScreenTitle("My orders") } }
}

/** What the home screen shows after loading the orders. */
private sealed interface OrdersLine {
    data class Count(val count: Int) : OrdersLine
    data class Unavailable(val code: String) : OrdersLine
}

@Composable
private fun HomeScreen(context: BrickContext) {
    val scope = rememberCoroutineScope()
    var orders by remember { mutableStateOf<OrdersLine?>(null) }
    // Every screen titles itself once: in the shell the top bar shows it, hosted bare it is the heading.
    StapelPage(Modifier.testTag("shop.home")) {
        StapelScreenTitle(SHOP_HOME_TITLE)
        AnalyticsConsentSheet(context.koin)
        orders?.let { result ->
            val text = when (result) {
                is OrdersLine.Count -> stapelString(ShopText.OrdersCount, "count" to result.count)
                is OrdersLine.Unavailable -> stapelString(ShopText.OrdersUnavailable, "code" to result.code)
            }
            StapelText(text, Modifier.testTag("shop.home.orders"))
        }
        StapelButton(stapelString(ShopText.LoadOrders), {
            scope.launch {
                orders = when (val r = context.koin.get<OrdersApi>().listOrders()) {
                    is StapelResult.Ok -> OrdersLine.Count(r.value.size)
                    is StapelResult.Err -> OrdersLine.Unavailable(r.error.code.value)
                }
            }
        }, testTag = "shop.home.load", event = ShopEvents.OrdersRequested)
        PushControls(context)
        WebAppControls()
    }
}

/** The installable web app (stapel-pwa): install, the iOS instructions, a waiting build. Nothing off the web. */
@Composable
private fun WebAppControls() {
    val pwa = remember { platformPwa() }
    val scope = rememberCoroutineScope()
    val install by pwa.install.collectAsState()
    val update by pwa.update.collectAsState()
    when (install) {
        PwaInstall.Prompt -> StapelButton(
            stapelString(ShopText.Install), { scope.launch { pwa.requestInstall() } }, testTag = "shop.home.install",
            event = ShopEvents.InstallRequested,
        )
        PwaInstall.IosManual -> StapelText(stapelString(ShopText.InstallOnIos), Modifier.testTag("shop.home.install_ios"))
        PwaInstall.Installed, PwaInstall.Unsupported -> Unit
    }
    if (update == PwaUpdate.Waiting) {
        StapelButton(stapelString(ShopText.UpdateReady), { pwa.applyUpdate() }, testTag = "shop.home.update", event = ShopEvents.UpdateApplied)
    }
}

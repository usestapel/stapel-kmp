package shop.web

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import shop.ShopApp
import shop.createWebShopApp

@JsFun("(top) => { globalThis.shopApp = { ready: true, top }; }")
private external fun announce(top: String)

/**
 * The shop in the page: the address follows the navigation (`index.html#/…`; a reload or a shared link
 * opens the same screen), back and forward walk it. `globalThis.shopApp` names the top screen once one is
 * up (the smoke waits for it).
 */
@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    val app = createWebShopApp()
    ComposeViewport {
        ShopApp(app)
        LaunchedEffect(app) {
            val navigator = app.navigator.filterNotNull().first()
            navigator.state.collect { state -> state.top?.let { announce(it.route.toString()) } }
        }
    }
}

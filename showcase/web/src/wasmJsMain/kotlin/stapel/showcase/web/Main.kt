package stapel.showcase.web

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import kotlinx.browser.document
import stapel.navigation.compose.WebHistory
import stapel.showcase.gallery.Gallery
import stapel.showcase.gallery.generated.discoveredCatalogs

@JsFun("(text) => { if (navigator.clipboard) navigator.clipboard.writeText(text).catch(() => {}); }")
private external fun copyToClipboard(text: String)

@JsFun("(stories, catalogs) => { globalThis.stapelShowcase = { stories, catalogs }; }")
private external fun announce(stories: Int, catalogs: Int)

/**
 * Opens the Stapel showcase gallery in the page. The address fragment is the page's route
 * (`#/s/ui/button?skin=Foundation`, `#/c/auth`): opened at start, rewritten on every navigation, and the
 * browser's back and forward walk the pages. `globalThis.stapelShowcase` tells a test what was found.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    val catalogs = discoveredCatalogs.map { it.catalog }
    announce(catalogs.sumOf { it.stories.size }, catalogs.size)
    ComposeViewport(document.body!!) {
        Gallery(catalogs = catalogs, copyText = ::copyToClipboard, webHistory = WebHistory())
    }
}

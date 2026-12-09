package stapel.showcase.web

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import kotlinx.browser.document
import kotlinx.browser.window
import stapel.showcase.gallery.Gallery
import stapel.showcase.gallery.generated.discoveredCatalogs

@JsFun("(text) => { if (navigator.clipboard) navigator.clipboard.writeText(text).catch(() => {}); }")
private external fun copyToClipboard(text: String)

@JsFun("(stories, catalogs) => { globalThis.stapelShowcase = { stories, catalogs }; }")
private external fun announce(stories: Int, catalogs: Int)

/**
 * Opens the Stapel showcase gallery in the page. The address fragment opens a page at start:
 * `#/s/ui/button?skin=Foundation`, `#/c/auth`. `globalThis.stapelShowcase` tells a test what was found.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    val catalogs = discoveredCatalogs.map { it.catalog }
    announce(catalogs.sumOf { it.stories.size }, catalogs.size)
    val link = window.location.hash.removePrefix("#").takeIf { it.isNotEmpty() }
    ComposeViewport(document.body!!) {
        Gallery(catalogs = catalogs, initialLink = link, copyText = ::copyToClipboard)
    }
}

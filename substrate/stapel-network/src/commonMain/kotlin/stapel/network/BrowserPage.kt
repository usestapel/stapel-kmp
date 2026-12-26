package stapel.network

import stapel.result.InternalStapelApi

/** Whether this runs in a browser page. */
@InternalStapelApi
public val inBrowserPage: Boolean get() = browserPageOrigin() != null

/** Whether this runs in a page of another origin than [url]'s, so that CORS decides which headers may be sent; false outside a browser. */
@InternalStapelApi
public fun crossOriginPage(url: String): Boolean = crossOrigin(browserPageOrigin(), url)

/** [page] is the page's origin, null outside a browser; one that cannot be compared counts as another origin. */
internal fun crossOrigin(page: String?, url: String): Boolean {
    val origin = WebUrl.parse(page ?: return false)?.origin
    return origin == null || origin != WebUrl.parse(url)?.origin
}

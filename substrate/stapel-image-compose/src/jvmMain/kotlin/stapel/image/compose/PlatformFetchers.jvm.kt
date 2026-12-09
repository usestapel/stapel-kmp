package stapel.image.compose

import coil3.Uri
import coil3.fetch.Fetcher

// No blob: URLs outside a page: pickers answer file:// and content:// previews, which Coil reads itself.
internal actual fun platformFetchers(): List<Fetcher.Factory<Uri>> = emptyList()

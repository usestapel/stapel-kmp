package stapel.image.compose

import coil3.Uri
import coil3.fetch.Fetcher

/** Fetchers this platform adds for schemes Coil does not read itself (`blob:` in a page). */
internal expect fun platformFetchers(): List<Fetcher.Factory<Uri>>

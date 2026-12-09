package stapel.navigation.compose

/** Not a page: no session history to follow. */
internal actual fun browserHistory(config: WebHistory): BrowserHistory? = null

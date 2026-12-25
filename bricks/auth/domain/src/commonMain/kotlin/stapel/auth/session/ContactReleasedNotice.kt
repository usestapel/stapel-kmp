package stapel.auth.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * That the e-mail or phone just proved was removed from another account which had never confirmed it
 * (`contact_released_from_another_account`), kept until the person is told. The same life as
 * [RemovedCredentialsNotice]: cleared by [acknowledge] and by the end of the session, never shown to another
 * account, back after a restart with a durable cache store.
 *
 * The screen that tells the person registers itself with [attach]; while one is attached and [pending] is true,
 * the default navigation bridge keeps sign-in open.
 */
public class ContactReleasedNotice internal constructor() {
    private val released = MutableStateFlow(false)
    private val attached = MutableStateFlow(0)

    /** Told when the person has read the notice. */
    internal var onRead: () -> Unit = {}

    /** True while there is something to tell. */
    public val pending: StateFlow<Boolean> = released.asStateFlow()

    /** How many screens that tell the person are on screen now. */
    public val screens: StateFlow<Int> = attached.asStateFlow()

    /** A screen that shows the notice appeared. Pair with [detach]. */
    public fun attach() {
        attached.update { it + 1 }
    }

    /** That screen left. */
    public fun detach() {
        attached.update { (it - 1).coerceAtLeast(0) }
    }

    /** The person has read the notice. */
    public fun acknowledge() {
        onRead()
        released.value = false
    }

    internal fun show(value: Boolean) {
        released.value = value
    }
}

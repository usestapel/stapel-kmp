package stapel.session

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import stapel.runtime.IdGenerator
import kotlin.concurrent.Volatile

/** A short text the tabs of one browser share (rule 20). Lives in `localStorage`; holds no token and no account id in clear. */
public interface OtherTabs {
    /** Emits when another tab wrote. A tab that was asleep may miss it: the text is read again when the person is back. */
    public val changes: Flow<Unit>

    /** What was written last by any tab; null when nothing was, or when it cannot be read. */
    public fun read(): String?

    /** Replaces the text for every tab. May throw. */
    public fun write(text: String)

    /** The ready-made choice for an app that wants none: [None]. */
    public companion object {
        /** Tells nobody and hears nobody: bound as `SessionQualifiers.OtherTabs` it switches rule 20 off. */
        public val None: OtherTabs = object : OtherTabs {
            override val changes: Flow<Unit> = emptyFlow()

            override fun read(): String? = null

            override fun write(text: String): Unit = Unit
        }
    }
}

/** The tabs of this page's origin; null outside a browser. `sessionModule()` uses it. */
public expect fun platformOtherTabs(namespace: String = "stapel.session"): OtherTabs?

/**
 * One thing a tab did: a sign-out names the account by a salted fingerprint. So does a sign-in ([out] null), within its [id], where
 * a page of an earlier version does not look; null: it is not known who signed in.
 */
internal class TabEvent(val id: String, val out: String?) {
    /** Whether [accountId] signed in; null when the event does not say who did. */
    fun signsIn(accountId: String): Boolean? = id.substringAfter(WHO, "").ifEmpty { null }?.isFingerprintOf(accountId.lowercase())

    fun signsOut(accountId: String?): Boolean = accountId != null && out != null && out.isFingerprintOf(accountId.lowercase())
}

/**
 * The last things the tabs did, oldest first, so that a tab that slept through several still learns whether its own account was
 * among them. Only what came after this tab's session began counts: that is what keeps an old sign-out from a newer session.
 */
internal class TabJournal(private val tabs: OtherTabs?, private val ids: IdGenerator, private val failed: (Throwable) -> Unit) {
    @Volatile
    private var seen: String? = null

    /** What is written so far is not about the session that begins now. */
    fun catchUp() {
        events().lastOrNull()?.let { seen = it.id }
    }

    /** What other tabs did since the last look. [keep]: it is news again at the next one. */
    fun news(keep: Boolean): List<TabEvent> {
        val all = events()
        val news = all.drop(all.indexOfLast { it.id == seen } + 1)
        if (!keep) news.lastOrNull()?.let { seen = it.id }
        return news
    }

    /** Tells the others of a sign-out of [signedOut], or, with null, that they should look who is signed in: [signedIn], where known. */
    fun tell(signedOut: String?, signedIn: String? = null) {
        val to = tabs ?: return
        val who = signedIn?.let { WHO + fingerprint(ids.salt(), it.lowercase()) }.orEmpty()
        val event = TabEvent(ids.salt() + who, signedOut?.let { fingerprint(ids.salt(), it.lowercase()) })
        seen = event.id
        guarded { to.write((listOf(VERSION) + (events() + event).takeLast(MOST).map { "${it.id} ${it.out ?: IN}" }).joinToString("\n")) }
    }

    private fun events(): List<TabEvent> {
        val lines = guarded { tabs?.read() }?.lines().orEmpty()
        if (lines.firstOrNull() != VERSION) return emptyList()
        return lines.drop(1).filter { ' ' in it }.map { line -> TabEvent(line.substringBefore(' '), line.substringAfter(' ').takeIf { it != IN }) }
    }

    private fun <T> guarded(call: () -> T): T? = try {
        call()
    } catch (e: Throwable) {
        // What JavaScript throws is no Exception.
        if (e !is Exception && !inBrowser) throw e
        failed(e)
        null
    }

    private companion object {
        const val VERSION = "1"
        const val IN = "in"
        const val MOST = 16
    }
}

private const val WHO = "|"

/** An id without its dashes. */
internal fun IdGenerator.salt(): String = uuid().replace("-", "")

@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.listings.seller

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.listings.api.model.ListingDraftRequest
import stapel.listings.api.model.ListingStatusEnum
import stapel.listings.api.model.ModerationStatus
import stapel.listings.api.model.PatchedListingDraft
import stapel.listings.seller.attributes.AttributeValue
import stapel.listings.seller.presentation.ComposeEffect
import stapel.listings.seller.presentation.ComposeIntent
import stapel.listings.seller.presentation.ComposePresenter
import stapel.session.SessionState
import stapel.wire.Maybe

/**
 * Random sequences of what a seller, the link, the moderators and the session may do, against a server that keeps
 * drafts. However they fall: "published" is said only when the board has exactly the last saved version, nothing is
 * published twice unless a verdict hid the first time, no text is left behind in silence, and nobody writes as
 * somebody else. A failure prints its seed and its steps.
 */
class ComposeWalkTest {
    @Test
    fun publishedIsSaidOnlyOfWhatTheBoardHas() = runTest {
        for (seed in 1..SEEDS) {
            val walk = Walk(this, seed)
            try {
                repeat(STEPS) { walk.step() }
                walk.calm()
            } catch (e: AssertionError) {
                throw AssertionError("seed $seed: ${walk.steps.joinToString()}\n${e.message}", e)
            }
        }
    }

    private class Walk(private val test: TestScope, seed: Int) {
        private val random = Random(seed)
        private val existing = seed % 2 == 0
        private val f = SellerFixture(test, form = """[{"slug":"note","name":"Note","config":{"type":"string","maxLength":10}}]""")
        val steps = mutableListOf<String>()
        private val effects = mutableListOf<ComposeEffect>()
        private val holds = mutableListOf<CompletableDeferred<Unit>>()

        /** The title the form shows: what the seller wrote last. Null when they wrote nothing in this form. */
        private var typed: String? = null
        private var account = "u1"
        private var signedIn = true
        private var texts = 0

        /** The versions the seller was told of, or stopped waiting for: publishing one again is their own wish. */
        private val told = HashSet<Pair<Int, Int>>()
        private val verdicts = mutableListOf<Pair<Int, Int>>()
        private val p: ComposePresenter

        init {
            if (existing) {
                val status = listOf(ListingStatusEnum.Draft, ListingStatusEnum.Published, ListingStatusEnum.Pending, ListingStatusEnum.Rejected, ListingStatusEnum.Blocked, ListingStatusEnum.Expired)[seed / 2 % 6]
                f.draft(7, category = "12", title = "u1-0", description = "Works.", price = "45.00", images = listOf("stored/a"), status = status)
                f.versions[7] = 0
            }
            p = ComposePresenter(f.seller, f.context, if (existing) "7" else null)
            test.backgroundScope.launch { p.effects.collect { effects += it } }
            test.runCurrent()
        }

        private fun send(vararg intents: ComposeIntent) {
            intents.forEach(p::dispatch)
            test.runCurrent()
        }

        private fun edit() {
            val s = p.state.value
            if (signedIn && !s.signInRequired) {
                if (s.photos.isEmpty()) send(ComposeIntent.AddPhotos(listOf(picture("$account-${++texts}.jpg"))))
                if (s.content.categoryId == null) send(ComposeIntent.PickCategory("12", "Lamps"))
            }
            if (s.content.description.isEmpty()) send(ComposeIntent.SetDescription("Works well."))
            if (s.content.price.isEmpty()) send(ComposeIntent.SetPrice("45"))
            typed = "$account-${++texts}"
            send(ComposeIntent.SetTitle(typed.orEmpty()))
            if (random.nextInt(3) == 0) send(ComposeIntent.SetAnswer("note", AttributeValue.Text("n$texts")))
        }

        private fun signIn(id: String) {
            if (id != account) {
                typed = null
                forget()
            }
            account = id
            signedIn = true
            f.sessions.value = SessionState.Authenticated((++texts).toLong(), id)
            test.runCurrent()
        }

        private fun forget() {
            for ((id, version) in f.versions) told += id to version
        }

        private fun rest(millis: Int = 1401) {
            test.advanceTimeBy(millis.milliseconds)
            test.runCurrent()
        }

        fun step() {
            val fates = Fate.entries
            var closedByForce = false
            when (random.nextInt(23)) {
                in 0..2 -> note("edit") { edit() }
                in 3..4 -> note("rest") { rest() }
                in 5..8 -> note("publish") { send(ComposeIntent.Publish) }
                9 -> fates.random(random).let { note("publish will be $it") { f.next(SellerOps.PUBLISH, it) } }
                11 -> fates.random(random).let { note("save will be $it") { f.next(SellerOps.PATCH, it); f.next(SellerOps.CREATE, it) } }
                12 -> (1 + random.nextInt(2)).let { note("$it reads are lost") { repeat(it) { f.next(SellerOps.DRAFT, Fate.Lost) } } }
                10, 17 -> (1 + random.nextInt(2)).let { read ->
                    note("the publication and read $read are lost") {
                        f.next(SellerOps.PUBLISH, listOf(Fate.Lost, Fate.Garbled, Fate.Missed).random(random))
                        f.next(SellerOps.DRAFT, *Array(read) { if (it == read - 1) Fate.Lost else Fate.Ok })
                    }
                }
                13, 18, 19 -> listOf(ModerationStatus.Approved, ModerationStatus.Rejected, ModerationStatus.Rejected, ModerationStatus.NeedsReview).random(random).let { word ->
                    val id = f.published.lastOrNull()?.id ?: return
                    val held = f.drafts.getValue(id)
                    val waits = held.moderationStatus == ModerationStatus.Pending || held.moderationStatus == ModerationStatus.NeedsReview
                    if (!waits || held.moderationStatus == word) return
                    note("verdict $word") { verdicts += id to f.published.size; f.moderate(id, word) }
                }
                21, 22 -> listOf(ModerationStatus.Approved, ModerationStatus.Rejected).random(random).let { word ->
                    note("publish, the link drops, verdict $word at once") {
                        val before = f.published.size
                        f.next(SellerOps.PUBLISH, Fate.Lost)
                        f.draftHeard = { silence.takeIf { f.published.size > before } }
                        send(ComposeIntent.Publish)
                        f.draftHeard = { null }
                        f.published.drop(before).lastOrNull()?.let { verdicts += it.id to f.published.size; f.moderate(it.id, word) }
                    }
                }
                14 -> note("close") { send(ComposeIntent.Close) }
                15 -> if (p.state.value.leaving == null) note("stay") { send(ComposeIntent.DismissNotices) } else note("leave") {
                    closedByForce = true
                    forget()
                    send(ComposeIntent.Leave)
                }
                16 -> when {
                    !signedIn -> note("same account") { signIn(account) }
                    random.nextBoolean() -> note("session ends") { signedIn = false; f.sessions.value = SessionState.Unauthenticated(null); test.runCurrent() }
                    random.nextInt(3) == 0 -> note("another account") { signIn(if (account == "u1") "u2" else "u1") }
                    else -> return
                }
                else -> if (holds.isEmpty()) {
                    listOf(SellerOps.PUBLISH, SellerOps.PATCH, SellerOps.CREATE).random(random).let { op -> note("the next $op is slow") { holds += f.transport.holdNext(op) } }
                } else note("the slow answer comes") { release() }
            }
            check(closedByForce)
        }

        private fun release() {
            holds.forEach { it.complete(Unit) }
            holds.clear()
            test.runCurrent()
        }

        private fun note(name: String, act: () -> Unit) {
            steps += name
            act()
        }

        private fun check(closedByForce: Boolean) {
            for (effect in effects.toList()) {
                when (effect) {
                    is ComposeEffect.Published -> {
                        assertEquals(f.versions[effect.id], f.board[effect.id], "said to be published, but the board has another version")
                        typed?.let { assertEquals(it, f.drafts.getValue(effect.id).titleDraft, "said to be published, but not what the form held") }
                        told += effect.id to f.versions.getValue(effect.id)
                    }
                    ComposeEffect.Closed -> if (!closedByForce) typed?.let { text -> assertTrue(f.drafts.values.any { it.titleDraft == text }, "closed, and $text is nowhere") }
                }
                if (!existing) typed = null
            }
            effects.clear()
            for ((id, all) in f.published.withIndex().groupBy { it.value.id }) for ((one, two) in all.zipWithNext()) {
                if (one.value.version != two.value.version || (id to one.value.version) in told) continue
                // The status a listing goes to from off the board tells of its publication whatever the verdict.
                val telling = one.value.before.status in setOf(ListingStatusEnum.Draft, ListingStatusEnum.Expired, ListingStatusEnum.Archived)
                val hidden = !telling && verdicts.any { (listing, at) -> listing == id && at in one.index + 1..two.index }
                assertTrue(hidden, "version ${one.value.version} of $id was published twice")
            }
            for ((call, made) in f.fake.calls.zip(f.transport.madeFor)) {
                val title = when (val body = call.second.body) {
                    is ListingDraftRequest -> body.titleDraft
                    is PatchedListingDraft -> (body.titleDraft as? Maybe.Present)?.value
                    else -> null
                }
                if (title.isNullOrEmpty() || existing) continue
                assertEquals(title.substringBefore('-'), made.second, "$title was written as somebody else")
            }
        }

        /** The link is good again and the seller is back: the form can still be finished. */
        fun calm() = note("calm") {
            f.fates.clear()
            release()
            if (!signedIn) signIn(account)
            check(false)
            edit()
            test.advanceTimeBy(10.seconds)
            rest()
            check(false)
            assertEquals(false, p.state.value.publishing, "publishing never ends")
            val before = f.published.size
            val text = typed
            send(ComposeIntent.Publish)
            assertEquals(1, effects.count { it is ComposeEffect.Published }, "the form cannot be published any more: ${p.state.value}")
            assertEquals(before + 1, f.published.size)
            assertEquals(text, f.drafts.getValue(f.published.last().id).titleDraft)
            check(false)
        }
    }

    private companion object {
        const val SEEDS = 120
        const val STEPS = 25
    }
}

@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.listings.seller

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import stapel.listings.api.model.FeatureDto
import stapel.listings.api.model.ListingDraftRequest
import stapel.listings.api.model.ListingStatusEnum
import stapel.listings.api.model.ModerationStatus
import stapel.listings.api.model.PatchedListingDraft
import stapel.listings.model.ListingStatus
import stapel.listings.seller.attributes.AttributeValue
import stapel.listings.seller.presentation.ComposeEffect
import stapel.listings.seller.presentation.ComposeIntent
import stapel.listings.seller.presentation.ComposePresenter
import stapel.listings.seller.presentation.ComposeState
import stapel.listings.seller.presentation.FieldsState
import stapel.listings.seller.presentation.SaveState
import stapel.mvi.PresenterContext
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.session.SessionState
import stapel.wire.Maybe
import stapel.wire.WireJson

private const val COUNT = """[{"slug":"count","name":"Count","config":{"type":"int"}},{"slug":"note","name":"Since","config":{"type":"date"}}]"""

/**
 * Random sequences of what a seller may do in up to three forms, of one listing or of several, and of what the link,
 * the moderators, the app's gate and the session may do, against a server that keeps drafts. However they fall:
 * "published" is said only by a form whose text is on the board; nothing is published twice unless the seller could
 * know of the first time, a verdict hid it, or the server carried out a request the client had given up on; no form
 * writes over a text it has not shown; nothing is written for a form that was left; no text is left behind in silence;
 * answers stay in the category they were given in; nobody writes as somebody else; and a publication ends, and says
 * so. A failure prints its seed and its steps.
 */
class ComposeWalkTest {
    @Test
    fun publishedIsSaidOnlyOfWhatTheBoardHas() = runTest {
        for (seed in (1..SEEDS) + GUARDS) {
            val walk = Walk(this, seed)
            try {
                repeat(STEPS) { walk.step() }
                walk.calm()
            } catch (e: AssertionError) {
                throw AssertionError("seed $seed: ${walk.steps.joinToString()}\n${e.message}", e)
            } finally {
                walk.end()
            }
        }
    }

    /** One form on the screen, and what its seller saw and did there. */
    private class Form(val name: String, val address: String?, val scope: CoroutineScope, val presenter: ComposePresenter) {
        val state: ComposeState get() = presenter.state.value

        /** The title it showed last. */
        var shown = ""

        /** Every title it has shown: what its seller knows of. */
        val knows = HashSet<String>()

        /** How many publications the server had carried out when the form last learned how its listing stands. */
        var learned = 0
        var reading = true

        /** How many requests had been made when the seller left it; null while they are there. */
        var left: Int? = null
        var leftWith = ""
        var publishingAsLeft = false
    }

    private class Press(val id: Int, val at: Int, val learned: Int)

    private class Said(val form: Form, val effect: ComposeEffect, val board: Int?, val title: String?, val shown: String, val forced: Boolean)

    private class Walk(private val test: TestScope, seed: Int) {
        private val random = Random(seed)
        private val gateHolds = ArrayDeque<CompletableDeferred<Unit>>()
        private var gateRefuses = false
        private val gate = PublishGate {
            gateHolds.removeFirstOrNull()?.await()
            if (gateRefuses) StapelResult.Err(TransportFailure.Offline("gate")).also { gateRefuses = false } else StapelResult.Ok(Unit)
        }
        private val source = seed % 6 != 1
        private val f = SellerFixture(
            test, form = NOTE, gate = gate.takeIf { seed % 5 == 0 }, source = source,
            config = SellerConfig(place = FieldRule.Off, drafts = seed % 7 != 3),
        )
        val steps = mutableListOf<String>()
        private val said = mutableListOf<Said>()
        private val holds = mutableListOf<CompletableDeferred<Unit>>()
        private val forms = mutableListOf<Form>()
        private val everyone = mutableListOf<Form>()
        private val author = HashMap<String, Form>()
        private val presses = mutableListOf<Press>()
        private var account = "u1"
        private var signedIn = true
        private var texts = 0
        private var named = 0
        private var checked = 0
        private var forcing: Form? = null

        /** The versions the seller was told of: publishing one again is their own wish. */
        private val told = HashSet<Pair<Int, Int>>()
        private val verdicts = mutableListOf<Pair<Int, Int>>()

        /** What a check let pass because the very text it is about came by a save the client had given up on: the listing and its version. */
        val excused = HashSet<Pair<Int, Int>>()

        /** Versions sent to the moderators once more because no read could tell that they had been. */
        val again = HashSet<Pair<Int, Int>>()

        /** Whether the [version] of the listing [id] came by such a save; then [excused] has it. */
        private fun late(id: Int, version: Int): Boolean =
            f.writings.any { it.id == id && it.version == version && it.late }.also { if (it) excused += id to version }

        init {
            f.autoApprove = seed % 4 == 3
            f.forms["13"] = COUNT
            if (seed % 2 == 0 || !source) {
                val status = listOf(ListingStatusEnum.Draft, ListingStatusEnum.Published, ListingStatusEnum.Pending, ListingStatusEnum.Rejected, ListingStatusEnum.Blocked, ListingStatusEnum.Expired)[seed / 2 % 6]
                f.draft(
                    7, category = "12", title = "u1-0", description = "Works.", price = "45.00", images = listOf("stored/a"), status = status,
                    features = mapOf("note" to WireJson.decodeFromString(FeatureDto.serializer(), """{"type":"string","value":"old"}""")),
                )
                if (status == ListingStatusEnum.Rejected || status == ListingStatusEnum.Blocked) f.drafts[7] = f.drafts.getValue(7).copy(moderationStatus = ModerationStatus.Rejected)
                f.versions[7] = 0
                open(7)
            } else {
                open(null)
            }
        }

        private fun open(id: Int?): Form {
            val scope = CoroutineScope(test.backgroundScope.coroutineContext + Job(test.backgroundScope.coroutineContext[Job]))
            val form = Form("form ${++named}", id?.toString(), scope, ComposePresenter(f.seller, PresenterContext(scope), id?.toString()))
            forms += form
            everyone += form
            // Heard at once: how things stood when it was said.
            test.backgroundScope.launch(UnconfinedTestDispatcher(test.testScheduler)) {
                form.presenter.effects.collect { effect ->
                    val listing = (effect as? ComposeEffect.Published)?.id
                    val version = listing?.let { f.board[it] }
                    said += Said(form, effect, version, version?.let { titleOf(listing, it) }, form.shown, forcing === form)
                }
            }
            test.runCurrent()
            look()
            return form
        }

        private fun titleOf(id: Int, version: Int): String? = f.writings.firstOrNull { it.id == id && it.version == version }?.title ?: "u1-0".takeIf { id == 7 && version == 0 }

        private fun Form.send(vararg intents: ComposeIntent) {
            left = null
            intents.forEach(presenter::dispatch)
            test.runCurrent()
        }

        private val Form.usable: Boolean get() = state.let { it.offer != null && !it.loading && it.loadError == null }

        private fun edit(form: Form) {
            val s = form.state
            if (signedIn && !s.signInRequired) {
                if (s.photos.isEmpty()) form.send(ComposeIntent.AddPhotos(listOf(picture("$account-${++texts}.jpg"))))
                if (s.content.categoryId == null) form.send(ComposeIntent.PickCategory("12", "Lamps"))
            }
            if (s.content.description.isEmpty()) form.send(ComposeIntent.SetDescription("Works well."))
            if (s.content.price.isEmpty()) form.send(ComposeIntent.SetPrice("45"))
            val title = "$account-${++texts}"
            author[title] = form
            form.shown = title
            form.knows += title
            form.send(ComposeIntent.SetTitle(title))
            if (random.nextInt(3) == 0 && form.state.content.categoryId == "12" && form.state.schema != null) form.send(ComposeIntent.SetAnswer("note", AttributeValue.Text("n$texts")))
        }

        private fun publish(form: Form) {
            form.state.draftId?.let { presses += Press(it, f.published.size, form.learned) }
            form.send(ComposeIntent.Publish)
        }

        private fun leave(form: Form) {
            forcing = form
            form.leftWith = form.shown
            val publishing = form.state.publishing
            val underway = form.state.save == SaveState.Saving
            form.send(ComposeIntent.Leave)
            forcing = null
            // A save asked for before goes on.
            if (!underway) form.left = f.fake.calls.size
            form.publishingAsLeft = publishing
        }

        private fun drop(form: Form) {
            forms -= form
            form.scope.cancel()
            test.runCurrent()
        }

        private fun signIn(id: String) {
            account = id
            signedIn = true
            f.sessions.value = SessionState.Authenticated((++texts).toLong(), id)
            test.runCurrent()
        }

        private fun rest(millis: Int = 1401) {
            test.advanceTimeBy(millis.milliseconds)
            test.runCurrent()
        }

        fun step() {
            val fates = Fate.entries
            val form = forms.randomOrNull(random) ?: return note("a form is opened") { open(f.drafts.keys.randomOrNull(random)) }
            val on = form.name
            when (random.nextInt(31)) {
                in 0..2 -> if (form.usable) note("$on: edit") { edit(form) } else return
                in 3..4 -> note("rest") { rest() }
                in 5..8 -> note("$on: publish") { publish(form) }
                9 -> fates.random(random).let { note("publish will be $it") { f.next(SellerOps.PUBLISH, it) } }
                11 -> fates.random(random).let { note("save will be $it") { f.next(SellerOps.PATCH, it); f.next(SellerOps.CREATE, if (it == Fate.Late) Fate.Lost else it) } }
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
                    if (f.autoApprove) return
                    note("$on: publish, the link drops, verdict $word at once") {
                        val before = f.published.size
                        f.next(SellerOps.PUBLISH, Fate.Lost)
                        f.draftHeard = { silence.takeIf { f.published.size > before } }
                        publish(form)
                        f.draftHeard = { null }
                        f.published.drop(before).lastOrNull()?.let { verdicts += it.id to f.published.size; f.moderate(it.id, word) }
                    }
                }
                14 -> note("$on: close") { form.send(ComposeIntent.Close) }
                15 -> if (form.state.leaving == null) note("$on: stay") { form.send(ComposeIntent.DismissNotices) } else note("$on: leave") { leave(form) }
                16 -> when {
                    !signedIn -> note("same account") { signIn(account) }
                    random.nextBoolean() -> note("session ends") { signedIn = false; f.sessions.value = SessionState.Unauthenticated(null); test.runCurrent() }
                    random.nextInt(3) == 0 -> note("another account") { signIn(if (account == "u1") "u2" else "u1") }
                    else -> return
                }
                20 -> if (holds.size < 2 && random.nextInt(holds.size + 1) == 0) {
                    listOf(SellerOps.PUBLISH, SellerOps.PATCH, SellerOps.CREATE).random(random).let { op -> note("the next $op is slow") { holds += f.transport.holdNext(op) } }
                } else note("the slow one comes") { release() }
                23, 24 -> if (holds.size < 2 && random.nextInt(holds.size + 1) == 0) {
                    listOf(SellerOps.PUBLISH, SellerOps.PUBLISH, SellerOps.PATCH).random(random).let { op -> note("the next $op is long on its way") { holds += f.transport.delayNext(op) } }
                } else note("the slow one comes") { release() }
                25, 26 -> if (forms.size < 3) note("another form is opened") { open(f.drafts.keys.lastOrNull()) } else return
                27 -> if (form.state.leaving != null || random.nextInt(3) == 0) {
                    note("$on: leave, and it goes off the screen") { form.send(ComposeIntent.Close); leave(form); drop(form) }
                } else note("$on goes off the screen") { drop(form) }
                28 -> if (form.usable && form.state.content.categoryId != null) note("$on: another category") {
                    if (random.nextInt(3) == 0) f.forms.remove("13") else f.forms["13"] = COUNT
                    form.send(ComposeIntent.PickCategory(if (form.state.content.categoryId == "12") "13" else "12", "Other"))
                } else return
                29 -> if (holds.isEmpty() && form.usable && form.state.draftId != null) note("$on: publish is slow, the seller leaves, opens it again and publishes another text over a bad link") {
                    holds += f.transport.holdNext(SellerOps.PUBLISH)
                    publish(form)
                    val id = form.state.draftId
                    form.send(ComposeIntent.Close)
                    leave(form)
                    drop(form)
                    val again = open(id)
                    if (again.usable) edit(again)
                    rest()
                    f.next(SellerOps.PUBLISH, Fate.Missed)
                    holds += f.transport.delayNext(SellerOps.PUBLISH)
                    publish(again)
                } else return
                else -> when (random.nextInt(4)) {
                    0 -> note("the abandoned requests arrive") { f.land() }
                    1 -> note("the gate is slow") { gateHolds += CompletableDeferred<Unit>().also { holds += it } }
                    2 -> note("the gate refuses") { gateRefuses = true }
                    else -> choose(form)
                }
            }
            check()
        }

        /** The seller of a form that is behind says whose text stays. */
        private fun choose(form: Form) {
            if (!form.isBehind) return
            if (random.nextBoolean()) note("${form.name}: take the newer") {
                form.reading = true
                form.send(TAKE_NEWER)
            } else note("${form.name}: keep mine") {
                form.knows += f.writings.map { it.title }
                if (form.shown.isNotEmpty()) author[form.shown] = form
                form.send(KEEP_MINE)
            }
        }

        /** What was held first comes first. */
        private fun release() {
            holds.removeFirstOrNull()?.complete(Unit)
            test.runCurrent()
        }

        private fun note(name: String, act: () -> Unit) {
            steps += name
            act()
        }

        /** The forms are looked at: what they show, their sellers know. */
        private fun look() {
            for (form in forms) {
                val s = form.state
                if (form.reading && form.usable && (form.address == null || s.draftId != null)) {
                    form.reading = false
                    form.learned = f.published.size
                }
                if (s.loading) form.reading = true
                // A publication that ended while its seller was away: the form they come back to says so.
                if (form.publishingAsLeft && !s.publishing) {
                    form.publishingAsLeft = false
                    if (s.publishError == null && s.status in setOf(ListingStatus.Pending, ListingStatus.Published)) form.learned = f.published.size
                }
                form.shown = s.content.title
                if (form.shown.isNotEmpty()) form.knows += form.shown
            }
        }

        private fun check() {
            for (it in said) {
                val on = it.form.name
                when (val effect = it.effect) {
                    is ComposeEffect.Published -> {
                        if (it.shown.isNotEmpty() && it.shown != it.title && !late(effect.id, it.board ?: 0)) assertEquals(it.shown, it.title, "$on says it is published, but the board has another text; the draft has ${f.drafts.getValue(effect.id).titleDraft}")
                        it.board?.let { version -> told += effect.id to version }
                    }
                    ComposeEffect.Closed -> if (!it.forced && it.shown.isNotEmpty()) {
                        assertTrue(it.shown == "u1-0" || f.writings.any { w -> w.title == it.shown }, "$on closed, and ${it.shown} is nowhere")
                    }
                }
            }
            val closed = said.filter { it.effect is ComposeEffect.Closed || it.form.address != null }.map { it.form }
            said.clear()
            for (it in f.writings.drop(checked)) {
                val writer = author[it.title] ?: continue
                val other = author[it.over] ?: continue
                if (it.title != it.over && other !== writer && it.over !in writer.knows && !it.late && !late(it.id, it.version - 1)) fail("${writer.name} wrote ${it.title} over ${it.over} of ${other.name} without having shown it")
            }
            checked = f.writings.size
            for ((id, all) in f.published.withIndex().groupBy { it.value.id }) for ((one, two) in all.zipWithNext()) {
                if (one.value.version != two.value.version || (id to one.value.version) in told || one.value.late || two.value.late) continue
                if (presses.any { it.id == id && it.at <= two.index && it.learned > one.index }) continue
                // The status a listing goes to from off the board tells of its publication whatever the verdict.
                val telling = one.value.before.status in setOf(ListingStatusEnum.Draft, ListingStatusEnum.Expired, ListingStatusEnum.Archived)
                val hidden = !telling && (one.value.approved || verdicts.any { (listing, at) -> listing == id && at in one.index + 1..two.index })
                // Only the time of the last change could tell of it, and after a save nobody heard of that time proves nothing.
                val timeless = one.value.silent && f.unheard.any { (listing, at) -> listing == id && at <= two.index }
                if (timeless && !hidden) again += id to one.value.version
                assertTrue(hidden || timeless, "version ${one.value.version} of $id was published twice")
            }
            for ((at, made) in f.fake.calls.zip(f.transport.madeFor).withIndex()) {
                val (call, account) = made
                val (title, category, features) = when (val body = call.second.body) {
                    is ListingDraftRequest -> Triple(body.titleDraft, body.categoryId, body.featuresDraft)
                    is PatchedListingDraft -> Triple((body.titleDraft as? Maybe.Present)?.value, (body.categoryId as? Maybe.Present)?.value, (body.featuresDraft as? Maybe.Present)?.value)
                    else -> continue
                }
                if (category == "13") assertTrue(features.orEmpty().none { it.key == "note" }, "a note of another category was saved as this one's")
                val writer = author[title] ?: continue
                writer.left?.takeIf { title == writer.leftWith && everyone.none { it !== writer && title in it.knows } }?.let { left -> assertTrue(at < left || writer.publishingAsLeft || writer.state.publishing, "$title was written after ${writer.name} was left") }
                if (call.first == SellerOps.CREATE) assertEquals(title.orEmpty().substringBefore('-'), account.second, "$title was written as somebody else")
            }
            for ((id, draft) in f.drafts) if (draft.categoryId == "13" && draft.featuresDraft.orEmpty()["note"] != null) {
                val all = f.writings.filter { it.id == id }
                val sources = listOfNotNull(all.lastOrNull(), all.lastOrNull { it.answers })
                if (sources.none { late(id, it.version) }) fail("the note of $id went to another category")
            }
            look()
            // A screen that closed is gone, or is a tab that stays.
            for (form in closed) if (form in forms && random.nextBoolean()) drop(form)
        }

        /** The link is good again and the seller is back: every form can still be finished, with or without another word. */
        fun calm() = note("calm") {
            f.fates.clear()
            gateRefuses = false
            f.land()
            while (holds.isNotEmpty()) release()
            f.forms["13"] = COUNT
            if (!signedIn) signIn(account)
            check()
            if (forms.isEmpty()) open(f.drafts.keys.lastOrNull())
            test.advanceTimeBy(10.seconds)
            rest()
            check()
            for (form in forms.toList()) finish(form)
        }

        private fun finish(form: Form) {
            if (form !in forms) return
            if (form.state.loadError != null) form.send(ComposeIntent.Retry)
            if (form.state.fields is FieldsState.Failed) form.send(ComposeIntent.Retry)
            assertEquals(false, form.state.publishing, "publishing never ends in ${form.name}")
            repeat(2) {
                while (form.isBehind) choose(form)
                look()
                if (form.state.content.title.isEmpty() || form.state.photos.isEmpty() || form.state.issues.isNotEmpty()) edit(form)
                look()
                publish(form)
                if (form.isBehind) return@repeat
                assertEquals(1, said.count { it.form === form && it.effect is ComposeEffect.Published }, "${form.name} cannot be published any more: ${form.state}")
                return check()
            }
            throw AssertionError("${form.name} stays behind: ${form.state}")
        }

        fun end() {
            f.fates.clear()
            holds.forEach { it.complete(Unit) }
            forms.forEach { it.scope.cancel() }
            test.runCurrent()
        }

        private val Form.isBehind: Boolean get() = state.behind
    }

    private companion object {
        /** Seed 301129 fails and is accepted: a text goes to the moderators a second time, for its first publication could not be read. */
        const val SEEDS = 400

        /** What the first seeds do not come to: a save that came late right after the save of publishing. */
        val GUARDS = listOf(200572, 200713)
        const val STEPS = 30
        val TAKE_NEWER: ComposeIntent = ComposeIntent.TakeNewer
        val KEEP_MINE: ComposeIntent = ComposeIntent.KeepMine
    }
}

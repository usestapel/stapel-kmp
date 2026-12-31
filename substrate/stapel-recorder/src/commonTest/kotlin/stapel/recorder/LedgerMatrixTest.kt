package stapel.recorder

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import stapel.audio.AudioFileFormat
import stapel.audio.AudioHandle
import stapel.audio.AudioStorage
import stapel.runtime.DeviceOnlyStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val ann = RecorderAccount.SignedIn("ann")
private val bob = RecorderAccount.SignedIn("bob")
private val guest = RecorderAccount.SignedIn("guest", guest = true)
private val everybody = listOf(ann, bob, guest, RecorderAccount.SignedOut, RecorderAccount.Unknown)

/** The process ended here: no code of the ledger catches it. */
private class Died : Error("the process ended")

/** What everybody would see, and what lies on the disk. */
private data class Picture(val lists: Map<String, List<String>>, val files: Set<String>)

/** A disk that outlives its programs; [at] is called at every point where the ledger waits for it. */
private class World {
    val account = MutableStateFlow<RecorderAccount>(ann)
    var at: (Int) -> Unit = {}
    var points = 0
    private val texts = mutableMapOf<String, String>()
    private val files = mutableSetOf<String>()
    private var dead = false

    private fun point() {
        if (dead) throw Died()
        at(++points)
        if (dead) throw Died()
    }

    fun die() {
        dead = true
    }

    private val store = object : DeviceOnlyStore {
        override suspend fun read(key: String): String? {
            point()
            return texts[key].also { point() }
        }

        override suspend fun write(key: String, value: String?) {
            point()
            if (value == null) texts.remove(key) else texts[key] = value
            point()
        }
    }

    private val storage = object : AudioStorage by AudioStorage.memory() {
        override suspend fun delete(handle: AudioHandle): Boolean {
            point()
            files -= handle.id
            point()
            return true
        }
    }

    /** A new program over the same disk. */
    fun start(): RecorderLedger {
        dead = false
        return RecorderLedger(store, RecorderFiles(storage) { it }, account)
    }

    fun write(name: String) {
        point()
        files += "rec/$name"
        point()
    }

    suspend fun session(ledger: RecorderLedger, id: String) {
        check(ledger.open(id, RecorderSpec(), Instant.fromEpochMilliseconds(1)))
        ledger.segmentOpened(id, piece("$id-0", closed = false))
        write("$id-0")
        ledger.segmentClosed(id, piece("$id-0"))
    }

    suspend fun recording(ledger: RecorderLedger, id: String) {
        session(ledger, id)
        ledger.finish(id, listOf(track("$id-0")), 5.seconds)
    }

    suspend fun picture(): Picture {
        at = {}
        val ledger = start()
        val lists = listOf(ann, bob, guest).associate { who ->
            account.value = who
            who.id to ledger.pending.first().map { it.id } + ledger.unfinished().map { "${it.id}…" }
        }
        return Picture(lists, files.toSet())
    }
}

private fun piece(name: String, closed: Boolean = true) =
    RecordingSegment(SourceKind.Microphone, FileRef("rec", name), AudioFileFormat.Wav, 0, if (closed) 5.seconds else null)

private fun track(name: String) = RecordedTrack(SourceKind.Microphone, FileRef("rec", name), AudioFileFormat.Wav, 5.seconds)

/** Something the ledger is asked to do, by [who]. */
private class Act(val name: String, val who: RecorderAccount, val run: suspend World.(RecorderLedger) -> Unit)

/** Every call that changes the ledger, disturbed at every point where it waits. */
class LedgerMatrixTest {
    private val acts = listOf(
        Act("discardOwn", ann) { it.discardOwn("ann") },
        Act("accepted", ann) { it.accepted("a1", "ann") },
        Act("merged", ann) { it.merged("guest", "ann") },
        Act("segmentClosed", ann) { it.segmentClosed("a2", piece("a2-0")) },
        Act("finish", ann) { it.finish("a2", listOf(track("a2-0")), 9.seconds) },
        Act("drop", ann) { it.drop("a2") },
        Act("discardOrphaned", RecorderAccount.SignedOut) { it.discardOrphaned() },
    )

    /** Two recordings of everybody: one finished, one running. */
    private suspend fun world(act: Act): Pair<World, RecorderLedger> {
        val world = World()
        val ledger = world.start()
        for ((who, letter) in listOf(ann to "a", bob to "b", guest to "g")) {
            world.account.value = who
            world.recording(ledger, letter + "1")
            world.session(ledger, letter + "2")
        }
        world.account.value = act.who
        world.points = 0
        return world to ledger
    }

    private class Undisturbed(val before: Picture, val after: Picture, val points: Int)

    private suspend fun undisturbed(act: Act): Undisturbed {
        val before = world(act).first.picture()
        val (world, ledger) = world(act)
        act.run(world, ledger)
        val points = world.points
        return Undisturbed(before, world.picture(), points)
    }

    @Test
    fun theAccountChangesAtEveryPoint() = runTest(timeout = 5.minutes) {
        var cases = 0
        for (act in acts) {
            val usual = undisturbed(act)
            assertTrue(usual.before != usual.after || act.name == "segmentClosed", act.name)
            for (at in 1..usual.points) for (next in everybody) {
                val (world, ledger) = world(act)
                world.at = { if (it == at) world.account.value = next }
                act.run(world, ledger)
                val seen = world.picture()
                // Orphans are deleted only while nobody is signed in.
                val allowed = if (act.name == "discardOrphaned") setOf(usual.before, usual.after) else setOf(usual.after)
                assertTrue(seen in allowed, "${act.name}, $next at $at: $seen")
                cases++
            }
        }
        assertTrue(cases > 100, "$cases")
    }

    @Test
    fun theProcessEndsAtEveryPoint() = runTest(timeout = 5.minutes) {
        var cases = 0
        for (act in acts) {
            val usual = undisturbed(act)
            for (at in 1..usual.points) {
                val (world, ledger) = world(act)
                world.at = { if (it == at) world.die() }
                try {
                    act.run(world, ledger)
                } catch (_: Died) {
                    // The next program goes on.
                }
                val seen = world.picture()
                assertTrue(seen == usual.before || seen == usual.after, "${act.name}, died at $at: $seen")
                world.account.value = act.who
                act.run(world, world.start())
                assertEquals(usual.after, world.picture(), "${act.name}, died at $at and asked again")
                cases++
            }
        }
        assertTrue(cases > 30, "$cases")
    }

    @Test
    fun theAccountChangesAndThenTheProcessEnds() = runTest(timeout = 5.minutes) {
        for (act in acts) {
            val usual = undisturbed(act)
            for (change in 1..usual.points) for (death in change..usual.points) for (next in listOf(bob, RecorderAccount.SignedOut)) {
                val (world, ledger) = world(act)
                world.at = {
                    if (it == change) world.account.value = next
                    if (it == death) world.die()
                }
                try {
                    act.run(world, ledger)
                } catch (_: Died) {
                    // The next program goes on.
                }
                val seen = world.picture()
                assertTrue(seen == usual.before || seen == usual.after, "${act.name}, $next at $change, died at $death: $seen")
            }
        }
    }

    @Test
    fun aRecordingBelongsToWhoeverStartedItOrDoesNotStart() = runTest {
        for (at in 1..6) for (next in everybody) {
            val world = World()
            world.at = { if (it == at) world.account.value = next }
            val opened = world.start().open("x", RecorderSpec(), Instant.fromEpochMilliseconds(1))
            val lists = world.picture().lists
            assertEquals(if (opened) listOf("x…") else emptyList(), lists["ann"], "$next at $at")
            assertEquals(emptyList(), lists.getValue("bob") + lists.getValue("guest"), "$next at $at")
        }
    }

    /** A person deletes at every point of a recording that runs, and the process may end at any later one. */
    @Test
    fun aDeletedRecordingLeavesNoSound() = runTest(timeout = 5.minutes) {
        var cases = 0
        for (at in 0..60) for (death in listOf(0) + (at + 1..at + 30)) {
            val world = World()
            val ledger = world.start()
            var discarded = false
            suspend fun step(work: suspend () -> Unit) {
                if (!discarded && world.points >= at) {
                    discarded = true
                    ledger.discardOwn("ann")
                }
                work()
            }
            check(ledger.open("x", RecorderSpec(), Instant.fromEpochMilliseconds(1)))
            world.points = 0
            world.at = { if (death != 0 && it == death) world.die() }
            try {
                var mayWrite = false
                for (n in 0..1) {
                    step { mayWrite = ledger.segmentOpened("x", piece("x-$n", closed = false)) }
                    step { if (mayWrite) world.write("x-$n") }
                    step { ledger.segmentClosed("x", piece("x-$n")) }
                }
                step { mayWrite = ledger.segmentOpened("x", piece("x", closed = false)) }
                step { if (mayWrite) world.write("x") }
                step { ledger.finish("x", listOf(track("x")), 5.seconds) }
                step { }
            } catch (_: Died) {
                // The next program goes on.
            }
            val seen = world.picture()
            val label = "deleted after $at, died at $death"
            if (discarded && death == 0) assertEquals(emptySet(), seen.files, label)
            // Nothing lies on the disk that nobody can see.
            if (seen.lists["ann"].isNullOrEmpty()) assertEquals(emptySet(), seen.files, label)
            cases++
        }
        assertTrue(cases > 1000, "$cases")
    }
}

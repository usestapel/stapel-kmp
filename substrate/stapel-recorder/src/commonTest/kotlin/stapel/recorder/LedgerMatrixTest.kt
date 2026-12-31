package stapel.recorder

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import stapel.audio.AudioFileFormat
import stapel.audio.AudioHandle
import stapel.audio.AudioStorage
import stapel.runtime.DeviceOnlyStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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

/** No room for the ledger's text. */
private class DiskFull : Exception("disk full")

/** What everybody would see, and what lies on the disk. */
private data class Picture(val lists: Map<String, List<String>>, val files: Set<String>)

/** A disk that outlives its programs; [at] is called at every point where the ledger waits for it. */
private class World {
    val account = MutableStateFlow<RecorderAccount>(ann)
    var at: (Int) -> Unit = {}
    var points = 0
    val texts = mutableMapOf<String, String>()

    /** Whether the write with this number, counted from the last reset, fails. */
    var fails: (Int) -> Boolean = { false }
    var writes = 0

    /** Whether files cannot be deleted either. */
    var stuck = false
    private val files = mutableSetOf<String>()
    private var dead = false

    private suspend fun point() {
        yield()
        if (dead) throw Died()
        at(++points)
        if (dead) throw Died()
    }

    /** One byte of the ledger goes bad; what it is then, as a lenient platform reads it. */
    fun spoil(at: Double): Pair<String, String>? {
        val (key, text) = texts.entries.lastOrNull() ?: return null
        val bytes = text.encodeToByteArray()
        bytes[(bytes.size * at).toInt()] = 0xff.toByte()
        return key to bytes.decodeToString().also { texts[key] = it }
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
            if (fails(++writes)) throw DiskFull()
            if (value == null) texts.remove(key) else texts[key] = value
            point()
        }
    }

    private val storage = object : AudioStorage by AudioStorage.memory() {
        override suspend fun delete(handle: AudioHandle): Boolean {
            point()
            if (!stuck) files -= handle.id
            point()
            return !stuck
        }
    }

    /** A new program over the same disk. */
    fun start(): RecorderLedger {
        dead = false
        return RecorderLedger(store, RecorderFiles(storage) { it }, account)
    }

    suspend fun write(name: String) {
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
        fails = { false }
        stuck = false
        return seenBy(start())
    }

    suspend fun seenBy(ledger: RecorderLedger): Picture {
        val lists = listOf(ann, bob, guest).associate { who ->
            account.value = who
            who.id to ledger.pending.first().map { it.id } + ledger.unfinished().map { cut ->
                "${cut.id}…" + cut.segments.joinToString("") { if (it.duration == null) "?" else "!" }
            }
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
        Act("open", ann) {
            try {
                it.open("a3", RecorderSpec(), Instant.fromEpochMilliseconds(3))
            } catch (_: IllegalArgumentException) {
                // It was noted before.
            }
        },
        Act("segmentOpened", ann) { it.segmentOpened("a2", piece("a2-1", closed = false)) },
        Act("segmentClosed", ann) { it.segmentClosed("a2", piece("a2-1")) },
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
        world.writes = 0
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
            assertTrue(usual.before != usual.after, act.name)
            for (at in 1..usual.points) for (next in everybody) {
                val (world, ledger) = world(act)
                world.at = { if (it == at) world.account.value = next }
                act.run(world, ledger)
                val seen = world.picture()
                // Orphans are deleted only while nobody is signed in, and a recording starts only for who is there.
                val allowed = if (act.name == "discardOrphaned" || act.name == "open") setOf(usual.before, usual.after) else setOf(usual.after)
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

    /** Two calls at once end as one after the other. */
    @Test
    fun twoCallsOverlap() = runTest(timeout = 5.minutes) {
        val mine = acts.filter { it.who == ann }
        for (one in mine) for (two in mine) {
            suspend fun oneByOne(first: Act, second: Act): Picture {
                val (world, ledger) = world(first)
                first.run(world, ledger)
                second.run(world, ledger)
                return world.picture()
            }
            val allowed = setOf(oneByOne(one, two), oneByOne(two, one))
            for (late in 0..6) {
                val (world, ledger) = world(one)
                coroutineScope {
                    launch { one.run(world, ledger) }
                    launch {
                        repeat(late) { yield() }
                        two.run(world, ledger)
                    }
                }
                val seen = world.picture()
                assertTrue(seen in allowed, "${one.name} and ${two.name}, $late later: $seen")
            }
        }
    }

    /** The text goes bad at every point: it is kept or written whole again, and nobody's sound is gone or shown wrongly. */
    @Test
    fun aByteGoesBadAtEveryPoint() = runTest(timeout = 5.minutes) {
        var kept = 0
        for (act in acts) {
            val usual = undisturbed(act)
            for (at in 0..usual.points) for (where in listOf(0.0, 0.03, 0.5, 0.99)) {
                val label = "${act.name}, damaged at $at, $where"
                val (world, ledger) = world(act)
                var bad: Pair<String, String>? = null
                if (at == 0) bad = world.spoil(where)
                world.at = { if (it == at) bad = world.spoil(where) }
                act.run(world, ledger)
                val seen = world.picture()
                val (key, raw) = checkNotNull(bad)
                if (world.texts[key] != raw) {
                    assertEquals(usual.after, seen, label)
                    continue
                }
                kept++
                assertTrue(seen.files.containsAll(usual.after.files), label)
                // Only what was begun after the damage.
                val shown = seen.lists.values.flatten()
                assertTrue(shown.isEmpty() || (act.name == "open" && shown == listOf("a3…")), "$label: $shown")
                val next = world.start()
                assertEquals(1, next.unreadable.first(), label)
                world.account.value = ann
                world.recording(next, "new")
                next.discardOwn("ann")
                world.recording(next, "new2")
                assertEquals(listOf("new2"), world.start().pending.first().map { it.id }, label)
                assertEquals(raw, world.texts[key], label)
                assertTrue(world.seenBy(world.start()).files.containsAll(usual.after.files), label)
            }
        }
        assertTrue(kept > 50, "$kept")
    }

    /** No write works from some point on, or one does not; files can be deleted, or cannot be either. */
    @Test
    fun theDiskIsFullAtEveryWrite() = runTest(timeout = 5.minutes) {
        val deleting = setOf("discardOwn", "drop", "discardOrphaned", "merged")
        for (act in acts) {
            val usual = undisturbed(act)
            for (first in 1..3) for (last in listOf(first, Int.MAX_VALUE)) for (stuck in listOf(false, true)) for (restart in listOf(false, true)) {
                val label = "${act.name}, no room from write $first to $last, stuck $stuck, restart $restart"
                val (world, ledger) = world(act)
                world.fails = { it in first..last }
                world.stuck = stuck
                val failed = try {
                    act.run(world, ledger)
                    false
                } catch (_: DiskFull) {
                    true
                }
                if (failed && act.name in deleting) {
                    assertEquals(usual.after.lists, world.seenBy(ledger).lists, "$label: seen at once")
                    if (!stuck) assertEquals(usual.after.files, world.seenBy(ledger).files, "$label: the sound at once")
                }
                world.fails = { false }
                world.stuck = false
                if (!restart) {
                    // Any later use, by anybody.
                    world.account.value = bob
                    ledger.unfinished()
                }
                val seen = world.picture()
                when {
                    // Looking was a use too: with room again it finished the work.
                    !failed || (act.name in deleting && (!restart || last == first)) -> assertEquals(usual.after, seen, label)
                    act.name in deleting -> assertEquals(usual.before.lists, seen.lists, label)
                    else -> assertEquals(usual.before, seen, label)
                }
                world.account.value = act.who
                act.run(world, world.start())
                assertEquals(usual.after, world.picture(), "$label, asked again")
            }
        }
    }

    /** The recording that was to be deleted goes on, is finished, and is offered to nobody. */
    @Test
    fun aDeletionThatCouldNotBeWrittenIsNeverFollowedByTheRecording() = runTest {
        for (stuck in listOf(false, true)) {
            val (world, ledger) = world(acts.first())
            world.fails = { true }
            world.stuck = stuck
            assertFailsWith<DiskFull> { ledger.discardOwn("ann") }
            assertEquals(setOf("a2"), ledger.discarded.value)
            assertEquals(emptyList(), ledger.pending.first())
            world.fails = { false }
            world.stuck = false
            assertEquals(null, ledger.finish("a2", listOf(track("a2-0")), 9.seconds))
            assertEquals(emptyList(), ledger.pending.first())
            val seen = world.picture()
            assertEquals(emptyList(), seen.lists["ann"])
            assertEquals(setOf("rec/b1-0", "rec/b2-0", "rec/g1-0", "rec/g2-0"), seen.files)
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

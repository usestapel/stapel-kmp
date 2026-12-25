package stapel.cache.room

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import stapel.cache.CacheEvent
import stapel.cache.ManagedStapelCache
import stapel.cache.PartitionId
import stapel.cache.QuerySpec
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.cache.WipeTarget
import stapel.cache.WorkspacePartitions
import stapel.cache.WorkspaceScope
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.result.state.Resource
import stapel.wire.CacheKey
import org.junit.Assume.assumeFalse
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** One statement held inside the driver while its partition closes: the race of `CacheCloseRaceTest`, one step at a time. */
class CloseUnderARunningCallTest {
    private val directory = createTempDirectory("stapel-cache-close").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val tasks = QuerySpec(CacheKey.of("tasks", "list"), String.serializer(), "h1")

    @AfterTest
    fun cleanUp() {
        scope.cancel()
        directory.deleteRecursively()
    }

    private val failures = CopyOnWriteArrayList<CacheEvent.StorageFailed>()

    private fun factory(
        wait: Duration = 5.seconds,
        io: CoroutineDispatcher = Dispatchers.IO,
        driver: () -> SQLiteDriver = { BundledSQLiteDriver() },
    ) = RoomCacheStoreFactory(directory.path, RoomCacheOptions(io, driver)).also { it.closeWait = wait }

    private fun cache(factory: RoomCacheStoreFactory, workspaces: WorkspacePartitions? = null): ManagedStapelCache = StapelCache(
        StapelCacheConfig(
            json = Json,
            scope = scope,
            clock = Clock.System,
            storeFactory = factory,
            workspaces = workspaces,
            observer = { if (it is CacheEvent.StorageFailed) failures += it },
        ),
    )

    private fun files(account: String): File = File(directory, "stapel-cache/" + PartitionId.account(account).name)

    /** A cache whose account `u1` has a stored entry that is not in memory. */
    private suspend fun filled(factory: RoomCacheStoreFactory): ManagedStapelCache = cache(factory).also {
        it.setAccount("u1")
        it.write(tasks, "tasks-of-u1")
        it.setAccount("u2")
        it.setAccount("u1")
    }

    @Test
    fun aWipeWaitsForTheReadThatRunsAndThenDeletesTheFiles() = runBlocking {
        val driver = HoldingDriver()
        val cache = filled(factory { driver })
        val held = driver.holdNextRead()
        val read = scope.async { cache.peek(tasks) }
        held.awaitEntered()
        val wipe = scope.async { cache.wipe(WipeTarget.Account("u1")) }
        delay(300)
        assertFalse(wipe.isCompleted, "the wipe finished under a running read")
        assertEquals(0, driver.closedUnderAStatement.get(), "the database was closed under a running statement")
        held.release()
        withTimeout(5.seconds) {
            wipe.await()
            assertNull(read.await(), "a read that ended after the sign-out answered with the account's data")
        }
        assertEquals(0, driver.closedUnderAStatement.get(), "the database was closed under a running statement")
        assertFalse(files("u1").exists())
        cache.close()
    }

    @Test
    fun aReadThatDoesNotEndIsNeverClosedUnderAndTheLastOneToEndDeletesTheFiles() = runBlocking {
        val driver = HoldingDriver()
        val cache = filled(factory(wait = 200.milliseconds) { driver })
        val held = driver.holdNextRead()
        val read = scope.async { cache.peek(tasks) }
        held.awaitEntered()
        withTimeout(5.seconds) { assertFailsWith<IllegalStateException> { cache.wipe(WipeTarget.Account("u1")) } }
        assertEquals(0, driver.closedUnderAStatement.get(), "the database was closed under a running statement")
        withTimeout(5.seconds) {
            assertNull(cache.peek(tasks), "a signed-out account is still readable")
            assertFailsWith<IllegalStateException>("an account opened before its data was deleted") { cache.setAccount("u1") }
            cache.setAccount("u2")
            assertTrue(failures.isNotEmpty(), "a signed-out account's files stay on disk and nobody is told")
            cache.write(tasks, "tasks-of-u2")
            assertEquals("tasks-of-u2", cache.peek(tasks)?.data)
        }
        held.release()
        withTimeout(5.seconds) {
            assertNull(read.await())
            assertFalse(files("u1").exists(), "the files outlived the call that held them")
            cache.setAccount("u1")
            assertNull(cache.peek(tasks))
        }
        assertEquals(0, driver.closedUnderAStatement.get(), "the database was closed under a running statement")
        cache.close()
    }

    @Test
    fun anAccountThatIsBackBeforeItsReadEndsHasItsDataAndItsDatabaseStaysOpen() = runBlocking {
        val driver = HoldingDriver()
        val cache = filled(factory(wait = 200.milliseconds) { driver })
        val held = driver.holdNextRead()
        val read = scope.async { cache.peek(tasks) }
        held.awaitEntered()
        withTimeout(5.seconds) {
            cache.setAccount("u2")
            cache.setAccount("u1")
        }
        held.release()
        read.await()
        withTimeout(5.seconds) {
            assertEquals("tasks-of-u1", cache.peek(tasks)?.data)
            cache.write(tasks, "newer")
            cache.setAccount("u2")
            cache.setAccount("u1")
            assertEquals("newer", cache.peek(tasks)?.data)
        }
        assertEquals(0, driver.closedUnderAStatement.get())
        cache.close()
    }

    @Test
    fun aSignOutFromInsideAStorageCallOrACollectorDoesNotHang() = runBlocking {
        val driver = HoldingDriver()
        val cache = filled(factory(wait = 200.milliseconds) { driver })
        val inside = AtomicReference<Result<*>>()
        driver.onNextReads += { inside.set(runCatching { runBlocking { cache.wipe(WipeTarget.Account("u1")) } }) }
        withTimeout(5.seconds) { assertNull(cache.peek(tasks)) }
        assertTrue(inside.get().isFailure, "it cannot have deleted what its own call was reading")
        assertEquals(0, driver.closedUnderAStatement.get())
        assertFalse(files("u1").exists())

        cache.setAccount("u1")
        cache.write(tasks, "again")
        withTimeout(5.seconds) {
            cache.observe(tasks) { StapelResult.Err(TransportFailure.Offline()) }
                .onEach { if (it is Resource.Ready) cache.wipe(WipeTarget.Account("u1")) }
                .first { it !is Resource.Ready && !files("u1").exists() }
        }
        cache.close()
    }

    @Test
    fun aCallCancelledWhileItRunsIsStillWaitedFor() = runBlocking {
        val driver = HoldingDriver()
        val cache = filled(factory { driver })
        val held = driver.holdNextRead()
        val read = scope.async { cache.peek(tasks) }
        held.awaitEntered()
        read.cancel()
        val move = scope.async { cache.setAccount("u2") }
        delay(300)
        assertFalse(move.isCompleted)
        held.release()
        withTimeout(5.seconds) { move.await() }
        assertEquals(0, driver.closedUnderAStatement.get())
        cache.close()
    }

    @Test
    fun aWipeThatFailedIsFinishedByTheNextProcessBeforeAnotherAccountOpens() = runBlocking {
        val before = filled(factory())
        val left = files("u1")
        // Nothing can be deleted from a directory that is not writable.
        left.setWritable(false)
        assumeFalse("root writes anyway", left.canWrite())
        try {
            assertFailsWith<IOException> { before.wipe(WipeTarget.Account("u1")) }
            assertTrue(File(left, "cache.db").exists(), "inversion guard: the wipe failed and left the data")
            assertNull(before.peek(tasks))
            // The process dies here. In the next one it fails once more.
            val stuck = cache(factory())
            stuck.setAccount("u2")
            assertFailsWith<IOException>("data of an account that signed out can be read") { stuck.setAccount("u1") }
            assertNull(stuck.peek(tasks))
            stuck.setAccount("u2")
        } finally {
            left.setWritable(true)
        }
        // And in this one it can be done: nobody calls wipe, the other account just signs in.
        var leftWhenOpening: Boolean? = null
        val after = cache(factory { BundledSQLiteDriver().also { leftWhenOpening = left.exists() } })
        after.setAccount("u3")
        assertEquals(false, leftWhenOpening, "another account's database opened before the wipe was finished")
        assertEquals(setOf(PartitionId.account("u2").name, PartitionId.account("u3").name), File(directory, "stapel-cache").list()!!.toSet())
        after.setAccount("u1")
        assertNull(after.peek(tasks))
        after.close()
        before.close()
    }

    private val profile = QuerySpec(CacheKey.of("profile", "me"), String.serializer(), "h1")

    private fun mark(partition: PartitionId): File = File(directory, "stapel-cache/${partition.name}.wipe")

    private suspend fun eventually(what: String, within: Duration = 10.seconds, condition: () -> Boolean) {
        val seen = withTimeoutOrNull(within) { while (!condition()) delay(20) }
        assertTrue(seen != null, what)
    }

    /** Account `me` in workspace `a`, an entry in each of the two partitions, neither in memory. */
    private suspend fun inAWorkspace(factory: RoomCacheStoreFactory): ManagedStapelCache =
        cache(factory, WorkspacePartitions(accountWide = setOf("profile"))).also {
            repeat(2) { _ ->
                it.setAccount("me")
                it.setWorkspace("me", WorkspaceScope.Of("a"))
                if (it.peek(profile) == null) {
                    it.write(profile, "profile")
                    it.write(tasks, "tasks")
                    it.setAccount("other")
                }
            }
            it.setAccount("other")
            it.setAccount("me")
        }

    @Test
    fun aSignOutCutOffWhileTwoPartitionsAreStuckStillDeletesBoth() = runBlocking {
        val driver = HoldingDriver()
        val cache = inAWorkspace(factory(wait = 3.seconds) { driver })
        val partitions = listOf(PartitionId.account("me"), PartitionId.workspace("me", "a"))
        val held = List(2) { driver.holdNextRead() }
        val reads = listOf(scope.async { cache.peek(profile) }, scope.async { cache.peek(tasks) })
        held.forEach { it.awaitEntered() }

        val wipe = scope.launch { runCatching { cache.wipe(WipeTarget.Account("me")) } }
        eventually("a partition is waited for with no record that it is to be deleted", within = 2.seconds) { partitions.all { mark(it).exists() } }
        delay(100)
        wipe.cancel()
        held.forEach { it.release() }
        assertEquals(listOf(null, null), reads.map { it.await() })
        eventually("the files of a signed-out account stayed") { partitions.none { File(directory, "stapel-cache/${it.name}").exists() || mark(it).exists() } }
        assertEquals(0, driver.closedUnderAStatement.get())
        cache.close()
    }

    @Test
    fun aSignOutCutOffWhileAMoveIsStuckStillDeletesTheAccount() = runBlocking {
        val driver = HoldingDriver()
        val cache = inAWorkspace(factory(wait = 1.seconds) { driver })
        val held = driver.holdNextRead()
        val read = scope.async { cache.peek(tasks) }
        held.awaitEntered()
        val move = scope.launch { cache.setWorkspace("me", WorkspaceScope.Of("b")) }
        delay(100)
        val wipe = scope.launch { runCatching { cache.wipe(WipeTarget.Account("me")) } }
        delay(100)
        wipe.cancel()
        assertFalse(move.isCompleted, "inversion guard: the move no longer held the sign-out back")
        held.release()
        read.await()
        move.join()
        eventually("the files of a signed-out account stayed") { File(directory, "stapel-cache").list()!!.none { it.startsWith(PartitionId.account("me").name) } }
        cache.close()
    }

    @Test
    fun aDatabaseClosesOnTheIoDispatcherEvenWhenThatIsOneThread() = runBlocking {
        val driver = HoldingDriver()
        val io = Executors.newSingleThreadExecutor { Thread(it, "cache-io").apply { isDaemon = true } }.asCoroutineDispatcher()
        val cache = cache(factory(io = io) { driver })
        val rounds = scope.async {
            repeat(200) { round ->
                cache.setAccount("u${round % 2}")
                // Every write leaves Room's own refresh to run on the same thread, some of them behind another write.
                repeat(6) { i -> scope.launch { cache.write(QuerySpec(CacheKey.of("tasks", "k$i"), String.serializer(), "h1"), "round $round") } }
                if (round % 3 == 0) cache.write(tasks, "round $round")
            }
            cache.close()
        }
        // Awaited from outside: a close that blocks the only I/O thread cannot be cancelled.
        assertTrue(withTimeoutOrNull(60.seconds) { rounds.await() } != null, "a close and Room's refresh wait for each other")
        assertEquals(setOf("cache-io"), driver.closedOn.map { it.substringBefore(" @") }.toSet())
        io.close()
    }

    @Test
    fun anOpenCancelledHalfWayLeavesNoDatabaseOpen() = runBlocking {
        val driver = HoldingDriver()
        val factory = factory { driver }
        val held = HeldRead()
        driver.onNextOpen.set(held::run)
        val opening = scope.launch { factory.open(PartitionId.account("u1")) }
        held.awaitEntered()
        opening.cancel()
        held.release()
        opening.join()
        factory.destroy(PartitionId.account("u1"))
        assertTrue(driver.opened.get() > 0)
        assertEquals(driver.opened.get(), driver.closedOn.size, "a database nobody holds is still open")
    }
}

/** A read stopped inside the driver's `step` until [release]. */
internal class HeldRead {
    private val entered = CountDownLatch(1)
    private val released = CountDownLatch(1)

    fun run() {
        entered.countDown()
        released.await()
    }

    fun release() = released.countDown()

    fun awaitEntered() = assertTrue(entered.await(10, TimeUnit.SECONDS), "the read never reached the driver")
}

/** The bundled driver; each of [onNextReads] runs once, inside the `step` of the next read of an entry. */
internal class HoldingDriver(private val inner: SQLiteDriver = BundledSQLiteDriver()) : SQLiteDriver by inner {
    val onNextReads = ConcurrentLinkedQueue<() -> Unit>()
    val closedUnderAStatement = AtomicInteger()
    val opened = AtomicInteger()
    val closedOn = CopyOnWriteArrayList<String>()

    /** Runs once, before the next database file opens. */
    val onNextOpen = AtomicReference<(() -> Unit)?>()

    fun holdNextRead() = HeldRead().also { onNextReads += it::run }

    override fun open(fileName: String): SQLiteConnection {
        onNextOpen.getAndSet(null)?.invoke()
        val connection = inner.open(fileName)
        opened.incrementAndGet()
        val running = AtomicInteger()
        return object : SQLiteConnection by connection {
            override fun prepare(sql: String): SQLiteStatement {
                val statement = connection.prepare(sql)
                return object : SQLiteStatement by statement {
                    override fun step(): Boolean {
                        running.incrementAndGet()
                        try {
                            if (sql.startsWith("SELECT * FROM entry")) onNextReads.poll()?.invoke()
                            return statement.step()
                        } finally {
                            running.decrementAndGet()
                        }
                    }
                }
            }

            override fun close() {
                closedOn += Thread.currentThread().name
                // Counted, not done: the process would crash instead of telling.
                if (running.get() > 0) closedUnderAStatement.incrementAndGet() else connection.close()
            }
        }
    }
}

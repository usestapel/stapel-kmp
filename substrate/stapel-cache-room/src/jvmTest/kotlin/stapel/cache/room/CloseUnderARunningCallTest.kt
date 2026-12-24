package stapel.cache.room

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.result.state.Resource
import stapel.wire.CacheKey
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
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

    private fun factory(wait: Duration = 5.seconds, driver: () -> SQLiteDriver = { BundledSQLiteDriver() }) =
        RoomCacheStoreFactory(directory.path, RoomCacheOptions(Dispatchers.IO, driver)).also { it.closeWait = wait }

    private fun cache(factory: RoomCacheStoreFactory): ManagedStapelCache = StapelCache(
        StapelCacheConfig(
            json = Json,
            scope = scope,
            clock = Clock.System,
            storeFactory = factory,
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
        driver.holdNextRead()
        val read = scope.async { cache.peek(tasks) }
        driver.entered.await()
        val wipe = scope.async { cache.wipe(WipeTarget.Account("u1")) }
        delay(300)
        assertFalse(wipe.isCompleted, "the wipe finished under a running read")
        assertEquals(0, driver.closedUnderAStatement.get(), "the database was closed under a running statement")
        driver.release.countDown()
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
        driver.holdNextRead()
        val read = scope.async { cache.peek(tasks) }
        driver.entered.await()
        withTimeout(5.seconds) { assertFailsWith<IllegalStateException> { cache.wipe(WipeTarget.Account("u1")) } }
        assertEquals("closing ${PartitionId.account("u1").name}", failures.first().operation)
        assertEquals(0, driver.closedUnderAStatement.get(), "the database was closed under a running statement")
        withTimeout(5.seconds) {
            assertNull(cache.peek(tasks), "a signed-out account is still readable")
            assertFailsWith<IllegalStateException>("an account opened before its data was deleted") { cache.setAccount("u1") }
            cache.setAccount("u2")
            cache.write(tasks, "tasks-of-u2")
            assertEquals("tasks-of-u2", cache.peek(tasks)?.data)
        }
        driver.release.countDown()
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
        driver.holdNextRead()
        val read = scope.async { cache.peek(tasks) }
        driver.entered.await()
        withTimeout(5.seconds) {
            cache.setAccount("u2")
            cache.setAccount("u1")
        }
        driver.release.countDown()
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
        driver.onNextRead.set { inside.set(runCatching { runBlocking { cache.wipe(WipeTarget.Account("u1")) } }) }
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
        driver.holdNextRead()
        val read = scope.async { cache.peek(tasks) }
        driver.entered.await()
        read.cancel()
        val move = scope.async { cache.setAccount("u2") }
        delay(300)
        assertFalse(move.isCompleted)
        driver.release.countDown()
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
}

/** The bundled driver; [onNextRead] runs once, inside the `step` of the next read of an entry. */
internal class HoldingDriver(private val inner: SQLiteDriver = BundledSQLiteDriver()) : SQLiteDriver by inner {
    val onNextRead = AtomicReference<(() -> Unit)?>()
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val closedUnderAStatement = AtomicInteger()

    /** Stops the next read inside `step` (then [entered] opens) until [release]. */
    fun holdNextRead() = onNextRead.set {
        entered.countDown()
        release.await()
    }

    override fun open(fileName: String): SQLiteConnection {
        val connection = inner.open(fileName)
        val running = AtomicInteger()
        return object : SQLiteConnection by connection {
            override fun prepare(sql: String): SQLiteStatement {
                val statement = connection.prepare(sql)
                return object : SQLiteStatement by statement {
                    override fun step(): Boolean {
                        running.incrementAndGet()
                        try {
                            if (sql.startsWith("SELECT * FROM entry")) onNextRead.getAndSet(null)?.invoke()
                            return statement.step()
                        } finally {
                            running.decrementAndGet()
                        }
                    }
                }
            }

            override fun close() {
                // Counted, not done: the process would crash instead of telling.
                if (running.get() > 0) closedUnderAStatement.incrementAndGet() else connection.close()
            }
        }
    }
}

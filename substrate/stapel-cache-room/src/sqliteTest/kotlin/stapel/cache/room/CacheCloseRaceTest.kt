package stapel.cache.room

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import stapel.cache.BoundEntry
import stapel.cache.CacheEvent
import stapel.cache.ManagedStapelCache
import stapel.cache.PartitionId
import stapel.cache.Persistence
import stapel.cache.QuerySpec
import stapel.cache.ReadPolicy
import stapel.cache.RevisionPage
import stapel.cache.RevisionSpec
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.cache.WipeTarget
import stapel.cache.WorkspacePartitions
import stapel.cache.WorkspaceScope
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.result.state.Resource
import stapel.wire.CacheKey
import stapel.wire.KeyPattern
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Screens read while the partition under them closes: real files, real threads, the public cache API only.
 * A database closed under a running statement is a crash of the whole test process, not a failed assertion.
 */
class CacheCloseRaceTest {
    private val dir = Path(SystemTemporaryDirectory, "stapel-cache-race-" + Random.nextLong().toULong().toString(16))
    private val problems = Channel<String>(Channel.UNLIMITED)
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> problems.trySend("uncaught: $e") },
    )

    private fun cache(workspaces: WorkspacePartitions? = null): ManagedStapelCache = StapelCache(
        StapelCacheConfig(
            json = Json,
            scope = scope,
            clock = Clock.System,
            storeFactory = RoomCacheStoreFactory(dir.toString(), RoomCacheOptions(Dispatchers.Default)),
            workspaces = workspaces,
            observer = { event -> if (event is CacheEvent.NotPersisted || event is CacheEvent.StorageFailed) problems.trySend("$event") },
        ),
    )

    private fun spec(i: Int, namespace: String = "tasks") = QuerySpec(
        CacheKey.of(namespace, "k$i"),
        String.serializer(),
        "s1",
        ReadPolicy.CacheFirst(Duration.INFINITE, Duration.INFINITE),
        Persistence.Durable,
    )

    private fun onDisk(partition: PartitionId): Boolean = SystemFileSystem.exists(Path(dir, "stapel-cache", partition.name))

    @AfterTest
    fun cleanUp() {
        scope.coroutineContext.job.cancel()
        deleteTree(dir)
    }

    private suspend fun attempt(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            problems.trySend("$what: $e")
        }
    }

    private fun found(): List<String> = buildList { while (true) add(problems.tryReceive().getOrNull() ?: break) }

    @Test
    fun readsThatRunWhileTheAccountIsWipedNeitherCrashNorKeepItsFiles() = runTest(timeout = 5.minutes) {
        withContext(Dispatchers.Default) {
            val cache = cache()
            repeat(WIPE_ROUNDS) { round ->
                cache.setAccount("u1")
                repeat(READS) { cache.write(spec(it), "x".repeat(20_000)) }
                // Closed and opened again: the reads below go to the file, not to memory.
                cache.setAccount("u2")
                cache.setAccount("u1")
                val reads = (0 until READS).map { i -> scope.launch { attempt("read") { cache.peek(spec(i)) } } }
                attempt("wipe in round $round") { cache.wipe(WipeTarget.Account("u1")) }
                assertFalse(onDisk(PartitionId.account("u1")), "round $round: the files of a signed-out account are on disk; ${found()}")
                reads.joinAll()
                assertFalse(onDisk(PartitionId.account("u1")), "round $round: a late read brought the files back")
            }
            cache.close()
        }
        assertEquals(emptyList(), found())
    }

    /** Every value names the partition it was written in: `<account>/<workspace>|…`, `<account>|…` for account-wide data. */
    @Test
    fun readsWritesAndObserversSurviveSignOutsAccountSwitchesAndMoves() = runTest(timeout = 5.minutes) {
        withContext(Dispatchers.Default) {
            val cache = cache(WorkspacePartitions(accountWide = setOf("profile")))
            repeat(MOVE_ROUNDS) { round ->
                val account = "u${round % 2}"
                val workspace = "w${round % 3}"
                val owner = "$account/$workspace"
                attempt("sign-in") {
                    cache.setAccount(account)
                    cache.setWorkspace(account, WorkspaceScope.Of(workspace))
                }
                val tasks = (0 until KEYS).map { cache.bind(spec(it)) }
                val profile = cache.bind(spec(0, "profile"))
                tasks.forEach { it.write("$owner|" + "x".repeat(8_000)) }
                profile.write("$account|")
                // Away and back, so what follows is read from the files.
                cache.setWorkspace(account, WorkspaceScope.None)
                cache.setWorkspace(account, WorkspaceScope.Of(workspace))
                val again = (0 until KEYS).map { cache.bind(spec(it)) }

                val running = buildList {
                    repeat(KEYS) { i ->
                        add(scope.launch { attempt("peek") { cache.peek(spec(i)) } })
                        add(scope.launch { attempt("bound peek") { again[i].expect(owner) } })
                        add(scope.launch { attempt("bound update") { again[i].update { it } } })
                        add(scope.launch { attempt("update") { cache.update(spec(i)) { it } } })
                    }
                    add(scope.launch { attempt("profile") { profile.expect(account) } })
                    add(scope.launch { attempt("invalidate") { cache.invalidate(KeyPattern.of("tasks")) } })
                }
                // A sync that starts after the switch waits for a workspace, like a screen: it ends with the round.
                val sync = scope.launch { attempt("sync") { rows(cache, owner).sync() } }
                // Where the round goes; a sign-out and a switch leave the workspace data waiting.
                val next = "w${(round + 1) % 3}".takeIf { round % 4 >= 2 }?.let { "$account/$it" }
                val shown = List(KEYS) { mutableListOf<String>() }
                val screens = (0 until KEYS).map { i ->
                    scope.launch {
                        attempt("observe") {
                            cache.observe(spec(i)) { StapelResult.Err(TransportFailure.Offline()) }.collect { if (it is Resource.Ready) shown[i] += it.data.substringBefore('|') }
                        }
                    }
                }
                when (round % 4) {
                    0 -> attempt("sign-out") {
                        cache.wipe(WipeTarget.Account(account))
                        cache.setAccount(null)
                        if (onDisk(PartitionId.account(account)) || onDisk(PartitionId.workspace(account, workspace))) {
                            problems.trySend("round $round: files left after the sign-out")
                        }
                    }
                    1 -> attempt("switch") { cache.setAccount("u${(round + 1) % 2}") }
                    2 -> attempt("move") { cache.setWorkspace(account, WorkspaceScope.Of(next!!.substringAfter('/'))) }
                    else -> attempt("move and drop") {
                        val kept = next!!.substringAfter('/')
                        cache.setWorkspace(account, WorkspaceScope.Of(kept))
                        cache.wipe(WipeTarget.Workspaces(account, except = kept))
                    }
                }
                // The old partition is gone for new reads, whatever still runs.
                repeat(KEYS) { i ->
                    cache.peek(spec(i))?.data?.let { if (it.startsWith("$owner|")) problems.trySend("round $round: $owner read after leaving it") }
                    again[i].peek()?.let { problems.trySend("round $round: a closed entry answered") }
                }
                withTimeout(1.minutes) { running.joinAll() }
                (screens + sync).forEach { it.cancelAndJoin() }
                shown.forEach { owners ->
                    val after = owners.dropWhile { it == owner }
                    if (after.any { it != next }) problems.trySend("round $round: a screen of $owner, then $next, showed $owners")
                }
            }
            cache.close()
        }
        assertEquals(emptyList(), found())
    }

    private suspend fun BoundEntry<String>.expect(owner: String) {
        val seen = peek()?.data ?: return
        if (!seen.startsWith("$owner|")) problems.trySend("read ${seen.substringBefore('|')} in $owner")
    }

    private fun rows(cache: ManagedStapelCache, owner: String) = cache.revisioned(
        RevisionSpec(CacheKey.of("tasks", "tree"), String.serializer(), "r1", itemId = { it }),
    ) { StapelResult.Ok(RevisionPage(List(20) { "$owner|$it" }, emptyList(), false, 1)) as StapelResult<RevisionPage<String>, TransportFailure> }

    private fun deleteTree(path: Path) {
        if (!SystemFileSystem.exists(path)) return
        if (SystemFileSystem.metadataOrNull(path)?.isDirectory == true) {
            SystemFileSystem.list(path).forEach { deleteTree(it) }
        }
        SystemFileSystem.delete(path)
    }

    private companion object {
        const val WIPE_ROUNDS = 60
        const val MOVE_ROUNDS = 80
        const val READS = 12
        const val KEYS = 4
    }
}

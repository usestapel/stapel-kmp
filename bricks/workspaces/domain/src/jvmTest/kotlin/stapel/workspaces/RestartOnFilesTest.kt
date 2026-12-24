package stapel.workspaces

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.serializer
import stapel.cache.CacheStoreFactory
import stapel.cache.PartitionId
import stapel.cache.QuerySpec
import stapel.cache.room.RoomCacheOptions
import stapel.cache.room.RoomCacheStoreFactory
import stapel.testing.FakeAnswer
import stapel.result.TransportFailure
import stapel.wire.CacheKey
import stapel.workspaces.model.ActiveWorkspaceState
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The active workspace over the store on disk, across a restart. */
class RestartOnFilesTest {
    private val directory = createTempDirectory("stapel-workspaces-restart").toFile()
    private val tasks = QuerySpec(CacheKey.of("tasks", "list"), String.serializer(), "h1")

    @AfterTest
    fun cleanUp() {
        directory.deleteRecursively()
    }

    private fun files(): CacheStoreFactory = RoomCacheStoreFactory(directory.path, RoomCacheOptions(Dispatchers.IO))

    private fun onDisk(workspace: String): Boolean = File(directory, "stapel-cache/" + PartitionId.workspace("me", workspace).name).exists()

    private suspend fun Fixture.await(id: String) {
        workspaces.active.first { (it as? ActiveWorkspaceState.Active)?.workspace?.id == id }
    }

    @Test
    fun aRestartWithoutANetworkOpensTheSameWorkspaceWithItsData() = runTest {
        val before = Fixture(this, Fixture.memoryCache(this, files()))
        before.preferred = "b"
        before.signIn()
        before.await("b")
        before.cache.write(tasks, "tasks-of-b")
        before.cache.close()

        val after = Fixture(this, Fixture.memoryCache(this, files()))
        after.transport.on(Ops.LIST) { FakeAnswer.Failure(TransportFailure.Offline()) }
        after.signIn()
        after.await("b")
        assertEquals("b", after.wire.current())
        assertEquals("tasks-of-b", after.cache.peek(tasks)?.data)
        after.cache.close()
    }

    @Test
    fun aProcessThatDiedInTheMiddleOfAMoveStartsInTheNewWorkspaceWithoutTheOldOnesFiles() = runTest {
        val onDisk = files()
        val deleting = CompletableDeferred<Unit>()
        val dying = object : CacheStoreFactory by onDisk {
            override suspend fun destroy(partition: PartitionId) {
                deleting.complete(Unit)
                awaitCancellation()
            }
        }
        val before = Fixture(this, Fixture.memoryCache(this, dying))
        before.preferred = "a"
        before.signIn()
        before.await("a")
        before.cache.write(tasks, "tasks-of-a")
        backgroundScope.async { before.workspaces.select("b") }
        deleting.await()
        assertTrue(onDisk("a"), "inversion guard: the old workspace's files are there when the process dies")

        val after = Fixture(this, Fixture.memoryCache(this, files()))
        after.preferred = before.preferred
        after.signIn()
        after.await("b")
        assertFalse(onDisk("a"), "the files of the workspace left outlived the restart")
        assertNull(after.cache.peek(tasks))
        after.cache.close()
    }
}

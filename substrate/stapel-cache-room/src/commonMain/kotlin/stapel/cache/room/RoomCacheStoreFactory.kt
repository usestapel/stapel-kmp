package stapel.cache.room

import androidx.room3.withWriteTransaction
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import stapel.cache.CacheStore
import stapel.cache.CacheStoreFactory
import stapel.cache.ListStore
import stapel.cache.PartitionId
import stapel.cache.PartitionStores
import stapel.cache.StoredEntry
import stapel.cache.StoredListHead
import stapel.cache.StoredListItem
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Options of [RoomCacheStoreFactory].
 *
 * @property ioContext where database and file work runs: the app's IO dispatcher
 *   (`StapelDispatchers.io`; the Koin module passes it). No default: a library never picks a
 *   dispatcher itself (gate G-R1).
 * @property driver creates the SQLite driver of each database; replace it to plug an encrypting or
 *   a system driver. Default: the bundled SQLite build, the same on every platform.
 * @property onDiscarded called when a partition's `cache.db` could not be used as found (unreadable
 *   file, a schema or store format from another version) and was deleted and recreated empty. The
 *   cache is disposable, so this is a metric, not an error.
 */
public class RoomCacheOptions(
    public val ioContext: CoroutineContext,
    public val driver: () -> SQLiteDriver = { BundledSQLiteDriver() },
    public val onDiscarded: (partition: PartitionId, cause: Throwable) -> Unit = { _, _ -> },
)

/**
 * Durable cache storage on Room 3: one `cache.db` per partition under `<directory>/stapel-cache/`.
 *
 * ```
 * <directory>/stapel-cache/app/cache.db           public data, kept on logout
 * <directory>/stapel-cache/u-<16 hex>/cache.db    one directory per account
 * ```
 * The app opts in by passing this factory to the cache (the default is the memory store); nothing
 * is discovered from the classpath. [destroy] closes the partition and deletes its directory with
 * every file in it (`-wal`, `-shm` included). `cache.db` is disposable: a file that cannot be
 * opened, that carries another schema, or another store format is deleted and recreated empty; a
 * version with a migration (1 → 2, the list tables) is migrated and keeps its entries.
 *
 * A database never closes under a running storage call. A close refuses new calls (they throw
 * `IllegalStateException`, which the cache reads as "nothing stored") and waits up to two seconds for the running
 * ones. If one is still running then, the close throws, the database stays open, and the last call to end closes it.
 * A [destroy] that did not finish for any reason leaves a mark beside the partition's directory; every
 * [open], also in a later process, finishes the marked ones first and refuses a partition that still cannot be deleted.
 *
 * Platform entry points pick the directory: `RoomCacheStoreFactory(context, options)` on Android
 * (`noBackupFilesDir`), `RoomCacheStoreFactory(options)` on iOS (Application Support, excluded from
 * backup); on the JVM the app passes a directory to this constructor, by default
 * `desktopDataDirectory(appId)`. On the JVM `stapel-cache/` and each partition directory are made
 * owner-only (`rwx------`, also when found wider) on POSIX file systems; the mobile directories are
 * inside the app's sandbox already.
 *
 * @param directory absolute path of the directory that will hold `stapel-cache/`.
 */
public class RoomCacheStoreFactory(
    directory: String,
    private val options: RoomCacheOptions,
) : CacheStoreFactory {
    private val root = Path(directory, ROOT_NAME)
    private val lock = Mutex()
    private val open = mutableMapOf<PartitionId, Handle>()

    /**
     * How long a close waits for running calls. Closes wait one after another, so several stuck partitions outlast the
     * session's budget for its sign-out hooks (3 s): the cache's wipe is not cancelled by it, and [destroy] leaves its
     * mark before it waits.
     */
    internal var closeWait: Duration = 2.seconds

    /** Always `true`: entries are files on disk. */
    override val durable: Boolean get() = true

    /**
     * Opens `cache.db` of [partition] (creating the directory), recreating it empty when it cannot be
     * used as found. Handles are counted: the database closes with the last [PartitionStores.close].
     *
     * @throws Exception when [partition] is marked for deletion and still cannot be deleted.
     */
    override suspend fun open(partition: PartitionId): PartitionStores = withContext(NonCancellable) {
        // Not cancellable: a database opened for a caller that left would stay open with nobody to close it.
        lock.withLock {
            finishWipes(partition)
            val handle = open[partition] ?: openHandle(partition).also { open[partition] = it }
            handle.gate.open()
            handle.refs++
            PartitionStores(
                entries = RoomCacheStore(handle.db.entries(), handle.gate),
                lists = RoomListStore(handle.db, handle.gate),
                close = { release(partition, handle) },
            )
        }
    }

    /** Closes the partition's database if open and deletes its directory with every file in it. */
    override suspend fun destroy(partition: PartitionId) {
        // Outside the lock: another partition's close may be waiting under it.
        withContext(options.ioContext) { mark(partition) }
        lock.withLock { finishWipe(partition) }
    }

    /** Partitions whose directory holds a database file, or that are marked for deletion; foreign directories are ignored. */
    override suspend fun listPartitions(): List<PartitionId> = lock.withLock {
        withContext(options.ioContext) {
            if (!SystemFileSystem.exists(root)) return@withContext emptyList()
            val stored = SystemFileSystem.list(root)
                .filter { dir -> DB_FILES.any { SystemFileSystem.exists(Path(dir, it)) } }
                .mapNotNull { PartitionId.parse(it.name) }
            (stored + marked()).distinct().sortedBy { it.name }
        }
    }

    /** Directory of [partition]; tests use it to assert on the file system. */
    internal fun partitionDir(partition: PartitionId): Path = Path(root, partition.name)

    private suspend fun release(partition: PartitionId, handle: Handle) = withContext(NonCancellable) {
        lock.withLock {
            handle.refs--
            if (handle.refs == 0 && open[partition] === handle) close(partition, handle)
        }
    }

    /** Closes the database once no call runs on it; throws, with the database still open, when one does not end. */
    private suspend fun close(partition: PartitionId, handle: Handle) {
        // Timed on the I/O dispatcher, where the calls run: the caller's clock may be a test's.
        check(withContext(options.ioContext) { handle.gate.shut(closeWait) }) {
            "a storage call of ${partition.name} did not end within $closeWait: its database closes when the call ends"
        }
        open.remove(partition)
        closeDatabase(handle.db, handle.work)
    }

    /**
     * Closes [db] on the I/O dispatcher. Room's `close` spins until its own background refresh ends, and the refresh
     * needs that dispatcher: [work], the parent of everything Room launches, ends first.
     */
    private suspend fun closeDatabase(db: CacheDatabase, work: Job) = withContext(NonCancellable + options.ioContext.minusKey(Job)) {
        work.cancelAndJoin()
        db.close()
    }

    /** The last call ended on a database whose close gave up waiting: closes it and finishes its deletion. */
    private suspend fun drained(partition: PartitionId, handle: Handle) = withContext(NonCancellable) {
        lock.withLock {
            if (open[partition] !== handle || !handle.gate.abandoned) return@withLock
            try {
                close(partition, handle)
                if (partition in withContext(options.ioContext) { marked() }) finishWipe(partition)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The mark stays: the next open deletes it. The call that ended here has its own result.
            }
        }
    }

    /** Finishes every marked deletion before [opening] opens; fails only when [opening] itself is still marked. */
    private suspend fun finishWipes(opening: PartitionId) {
        for (partition in withContext(options.ioContext) { marked() }) {
            try {
                finishWipe(partition)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (partition == opening) throw e
            }
        }
    }

    private suspend fun finishWipe(partition: PartitionId) {
        open[partition]?.let { close(partition, it) }
        withContext(options.ioContext) {
            deleteRecursively(partitionDir(partition))
            SystemFileSystem.delete(markOf(partition), mustExist = false)
        }
    }

    private fun markOf(partition: PartitionId): Path = Path(root, partition.name + WIPE_MARK)

    private fun mark(partition: PartitionId) {
        if (!SystemFileSystem.exists(partitionDir(partition))) return
        try {
            SystemFileSystem.sink(markOf(partition)).close()
        } catch (_: IOException) {
            // A full disk refuses the mark, not the deletion that follows.
        }
    }

    private fun marked(): List<PartitionId> {
        if (!SystemFileSystem.exists(root)) return emptyList()
        return SystemFileSystem.list(root).map { it.name }.filter { it.endsWith(WIPE_MARK) }
            .mapNotNull { PartitionId.parse(it.removeSuffix(WIPE_MARK)) }
    }

    private suspend fun openHandle(partition: PartitionId): Handle = withContext(options.ioContext) {
        val dir = partitionDir(partition)
        createOwnerOnlyDirectories(root)
        createOwnerOnlyDirectories(dir)
        val work = roomWork()
        val first = build(dir, work)
        try {
            verify(first)
            Handle(partition, first, work)
        } catch (e: CancellationException) {
            closeDatabase(first, work)
            throw e
        } catch (e: Exception) {
            closeDatabase(first, work)
            deleteDatabaseFiles(dir)
            options.onDiscarded(partition, e)
            val workAgain = roomWork()
            val second = build(dir, workAgain)
            try {
                verify(second)
            } catch (again: Exception) {
                closeDatabase(second, workAgain)
                throw again
            }
            Handle(partition, second, workAgain)
        }
    }

    /** Parent of the coroutines one database launches; Room takes it from the query context. */
    private fun roomWork(): CompletableJob = SupervisorJob(options.ioContext[Job])

    private fun build(dir: Path, work: Job): CacheDatabase =
        cacheDatabaseBuilder(Path(dir, DB_NAME).toString())
            .setDriver(options.driver())
            .setQueryCoroutineContext(options.ioContext + work)
            .addMigrations(MIGRATION_1_2)
            .fallbackToDestructiveMigration(dropAllTables = true)
            .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
            .build()

    /** Opens the connection (Room is lazy) and checks the store format. */
    private suspend fun verify(db: CacheDatabase) {
        val dao = db.entries()
        when (val format = dao.meta(FORMAT_KEY)) {
            null -> dao.putMeta(MetaRow(FORMAT_KEY, STORE_FORMAT.toString()))
            STORE_FORMAT.toString() -> Unit
            else -> throw IllegalStateException("cache.db store format $format, expected $STORE_FORMAT")
        }
    }

    private fun deleteDatabaseFiles(dir: Path) {
        DB_FILES.forEach { name ->
            val file = Path(dir, name)
            if (SystemFileSystem.exists(file)) SystemFileSystem.delete(file)
        }
    }

    private fun deleteRecursively(path: Path) {
        if (!SystemFileSystem.exists(path)) return
        if (SystemFileSystem.metadataOrNull(path)?.isDirectory == true) {
            SystemFileSystem.list(path).forEach { deleteRecursively(it) }
        }
        SystemFileSystem.delete(path)
    }

    private inner class Handle(partition: PartitionId, val db: CacheDatabase, val work: Job) {
        var refs: Int = 0
        val gate: CallGate = CallGate { drained(partition, this) }
    }

    internal companion object {
        const val ROOT_NAME: String = "stapel-cache"
        const val DB_NAME: String = "cache.db"
        val DB_FILES: List<String> = listOf(DB_NAME, "$DB_NAME-wal", "$DB_NAME-shm", "$DB_NAME-journal")

        /** Suffix of the empty file that marks a partition whose deletion has begun. */
        const val WIPE_MARK: String = ".wipe"
        const val FORMAT_KEY: String = "format"

        /**
         * Store format number (payload encoding, key encoding); a different number recreates the file.
         * 2: keys are `stapel-wire`'s `CacheKey.storageKey`.
         */
        const val STORE_FORMAT: Int = 2
    }
}

/** [CacheStore] over the `entry` table of one partition's `cache.db`; every call goes through its [CallGate]. */
internal class RoomCacheStore(private val dao: EntryDao, private val gate: CallGate) : CacheStore {
    override suspend fun get(storageKey: String): StoredEntry? = gate.call {
        dao.get(storageKey)?.let {
            StoredEntry(it.key, it.namespace, it.payload, it.schemaHash, it.fetchedAt, it.invalidated)
        }
    }

    override suspend fun put(entry: StoredEntry) {
        val row = EntryRow(
            key = entry.storageKey,
            namespace = entry.namespace,
            payload = entry.payload,
            schemaHash = entry.schemaHash,
            fetchedAt = entry.fetchedAtMillis,
            size = entry.payload.size.toLong(),
            invalidated = entry.invalidated,
        )
        gate.call { dao.put(row) }
    }

    override suspend fun delete(storageKey: String): Unit = gate.call { dao.delete(storageKey) }

    override suspend fun markInvalidated(keyPrefix: String): Int = gate.call { dao.markInvalidated(keyPrefix) }

    override suspend fun deletePrefix(keyPrefix: String): Int = gate.call { dao.deletePrefix(keyPrefix) }

    override suspend fun keys(keyPrefix: String): List<String> = gate.call { dao.keys(keyPrefix) }

    override suspend fun count(): Int = gate.call { dao.count() }

    override suspend fun clear(): Unit = gate.call { dao.clear() }
}

/**
 * [ListStore] over the `list_head`, `list_item` and `cursor` tables of one partition's `cache.db`;
 * every call that writes runs in one write transaction, and every call through the partition's [CallGate].
 */
internal class RoomListStore(private val db: CacheDatabase, private val gate: CallGate) : ListStore {
    private val dao = db.lists()

    private suspend fun <R> transaction(block: suspend () -> R): R = gate.call { db.withWriteTransaction { block() } }

    override suspend fun head(storageKey: String): StoredListHead? = gate.call {
        dao.head(storageKey)?.let {
            StoredListHead(
                it.key, it.namespace, it.envelope, it.nextAnchor, it.prevAnchor, it.hasNext, it.hasPrev,
                it.schemaHash, it.fetchedAt, it.invalidated,
            )
        }
    }

    override suspend fun items(storageKey: String): List<StoredListItem> =
        gate.call { dao.items(storageKey).map { StoredListItem(it.itemId, it.payload) } }

    override suspend fun replace(head: StoredListHead, items: List<StoredListItem>) {
        val rows = LinkedHashMap<String, StoredListItem>()
        items.forEach { rows[it.itemId] = it }
        transaction {
            dao.putHead(head.toRow(rows.values.sumOf { it.payload.size.toLong() }))
            dao.deleteItems(head.storageKey)
            dao.putItems(rows.values.mapIndexed { i, item -> ListItemRow(head.storageKey, item.itemId, i.toLong(), item.payload) })
        }
    }

    override suspend fun merge(head: StoredListHead, upserts: List<StoredListItem>, removedIds: Collection<String>) {
        transaction {
            dao.putHead(head.toRow(upserts.sumOf { it.payload.size.toLong() }))
            var next = (dao.maxPosition(head.storageKey) ?: -1L) + 1
            for (item in upserts) {
                if (dao.updatePayload(head.storageKey, item.itemId, item.payload) == 0) {
                    dao.putItems(listOf(ListItemRow(head.storageKey, item.itemId, next++, item.payload)))
                }
            }
            removedIds.distinct().chunked(ID_CHUNK).forEach { dao.deleteItemIds(head.storageKey, it) }
        }
    }

    override suspend fun delete(storageKey: String) {
        transaction {
            dao.deleteItems(storageKey)
            dao.deleteHead(storageKey)
            dao.deleteCursor(storageKey)
        }
    }

    override suspend fun markInvalidated(keyPrefix: String): Int = gate.call { dao.markInvalidated(keyPrefix) }

    override suspend fun deletePrefix(keyPrefix: String): Int = transaction {
        dao.deleteItemsPrefix(keyPrefix)
        dao.deleteCursorsPrefix(keyPrefix)
        dao.deleteHeadsPrefix(keyPrefix)
    }

    override suspend fun keys(keyPrefix: String): List<String> = gate.call { dao.keys(keyPrefix) }

    override suspend fun readCursor(storageKey: String): Long? = gate.call { dao.cursor(storageKey) }

    override suspend fun writeCursor(storageKey: String, value: Long): Unit = gate.call { dao.putCursor(CursorRow(storageKey, value)) }

    override suspend fun clear() {
        transaction {
            dao.clearItems()
            dao.clearHeads()
            dao.clearCursors()
        }
    }

    private fun StoredListHead.toRow(size: Long) = ListHeadRow(
        key = storageKey, namespace = namespace, envelope = envelope, nextAnchor = nextAnchor, prevAnchor = prevAnchor,
        hasNext = hasNext, hasPrev = hasPrev, schemaHash = schemaHash, fetchedAt = fetchedAtMillis, size = size,
        invalidated = invalidated,
    )

    private companion object {
        /** Bound variables per `IN (…)` statement, well under SQLite's limit. */
        const val ID_CHUNK = 500
    }
}

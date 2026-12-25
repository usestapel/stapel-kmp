package stapel.cache

import kotlinx.coroutines.await
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import stapel.wire.CacheKey
import kotlin.js.Promise
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * The IndexedDB store in Chrome: what one factory writes, a second factory over the same databases
 * (another page load) reads back; destroy deletes the database; unusable databases are recreated.
 * The behavioural contract runs in `stapel-cache-testing` (`IndexedDbContractTest`).
 */
class IndexedDbCacheStoreTest {
    private fun uniqueName() = "stapel-cache-test-" + Random.nextLong().toULong().toString(16)

    private val one = PartitionId.account("idb-one")

    private fun entry(key: String, bytes: ByteArray) = StoredEntry(key, "chat", bytes, "h1", 1_700_000_000_123L, false)

    private fun head(key: String) = StoredListHead(key, "chat", byteArrayOf(1, 2), "n", null, true, false, "h1", 42L, false)

    @Test
    fun entriesListsAndCursorsSurviveANewFactoryOverTheSameDatabases() = runTest {
        val name = uniqueName()
        val every = ByteArray(256) { it.toByte() }
        val first = IndexedDbCacheStoreFactory(name)
        val stores = first.open(one)
        stores.entries.put(entry("chat\u001Foutbox\u001F", every))
        stores.lists.replace(head("chat\u001Fthreads\u001F"), listOf(StoredListItem("b", byteArrayOf(2)), StoredListItem("a", byteArrayOf(1))))
        stores.lists.merge(head("chat\u001Fthreads\u001F"), listOf(StoredListItem("c", byteArrayOf(3))), listOf("b"))
        stores.lists.writeCursor("chat\u001Fthreads\u001F", Long.MAX_VALUE - 1)
        stores.close()

        val second = IndexedDbCacheStoreFactory(name)
        assertEquals(listOf(one), second.listPartitions())
        val again = second.open(one)
        try {
            assertEquals(entry("chat\u001Foutbox\u001F", every), again.entries.get("chat\u001Foutbox\u001F"))
            assertEquals(head("chat\u001Fthreads\u001F"), again.lists.head("chat\u001Fthreads\u001F"))
            assertEquals(
                listOf(StoredListItem("a", byteArrayOf(1)), StoredListItem("c", byteArrayOf(3))),
                again.lists.items("chat\u001Fthreads\u001F"),
            )
            assertEquals(Long.MAX_VALUE - 1, again.lists.readCursor("chat\u001Fthreads\u001F"))
        } finally {
            again.close()
            second.destroy(one)
        }
    }

    @Test
    fun aCacheValueWrittenBeforeAReloadIsReadByTheNextCache() = runTest {
        val name = uniqueName()
        val spec = QuerySpec(
            CacheKey.of("chat", "outbox"),
            ListSerializer(String.serializer()),
            "outbox-v1",
            ReadPolicy.CacheFirst(freshFor = kotlin.time.Duration.INFINITE, retainFor = kotlin.time.Duration.INFINITE),
            Persistence.Durable,
        )
        val before = cache(name)
        before.setAccount("idb-account")
        before.write(spec, listOf("waiting 1", "waiting 2"))
        before.close()

        val after = cache(name)
        after.setAccount("idb-account")
        try {
            assertEquals(listOf("waiting 1", "waiting 2"), after.peek(spec)?.data)
            assertTrue(after.capabilities.durable)
        } finally {
            after.close()
            IndexedDbCacheStoreFactory(name).let { f -> f.listPartitions().forEach { f.destroy(it) } }
        }
    }

    @Test
    fun destroyDeletesTheDatabaseAndAClosedHandleRefusesWork() = runTest {
        val name = uniqueName()
        val factory = IndexedDbCacheStoreFactory(name)
        val stores = factory.open(one)
        stores.entries.put(entry("a\u001F", byteArrayOf(1)))
        assertTrue("$name/${one.name}" in databaseNames())
        factory.destroy(one)
        assertFalse("$name/${one.name}" in databaseNames())
        assertEquals(emptyList(), factory.listPartitions())
        assertFailsWith<IllegalStateException> { stores.entries.get("a\u001F") }
    }

    @Test
    fun aLateCallOnAClosedHandleDoesNotBringADeletedDatabaseBack() = runTest {
        val name = uniqueName()
        val factory = IndexedDbCacheStoreFactory(name)
        val stores = factory.open(one)
        stores.entries.put(entry("a\u001F", byteArrayOf(1)))
        stores.close()
        factory.destroy(one)
        assertFailsWith<IllegalStateException> { stores.entries.get("a\u001F") }
        assertFalse("$name/${one.name}" in databaseNames())
    }

    @Test
    fun anotherTabDeletingThePartitionClosesThisConnectionAndTheNextCallReopensIt() = runTest {
        val name = uniqueName()
        val here = IndexedDbCacheStoreFactory(name)
        val stores = here.open(one)
        stores.entries.put(entry("a\u001F", byteArrayOf(1)))
        IndexedDbCacheStoreFactory(name).destroy(one)
        assertNull(stores.entries.get("a\u001F"))
        stores.entries.put(entry("b\u001F", byteArrayOf(2)))
        assertEquals(listOf("b\u001F"), stores.entries.keys(""))
        stores.close()
        here.destroy(one)
    }

    @Test
    fun aDatabaseOfAnotherFormatOrANewerSchemaIsRecreatedEmptyAndReported() = runTest {
        val name = uniqueName()
        seedForeignFormat("$name/${one.name}").await<JsAny?>()
        val discarded = mutableListOf<PartitionId>()
        val factory = IndexedDbCacheStoreFactory(name) { partition, _ -> discarded += partition }
        val stores = factory.open(one)
        assertNull(stores.entries.get("old\u001F"))
        stores.close()
        assertEquals(listOf(one), discarded)

        val two = PartitionId.account("idb-two")
        seedNewerVersion("$name/${two.name}").await<JsAny?>()
        val upgraded = factory.open(two)
        upgraded.entries.put(entry("x\u001F", byteArrayOf(1)))
        assertEquals(1, upgraded.entries.count())
        upgraded.close()
        assertEquals(listOf(one, two), discarded)
        factory.destroy(one)
        factory.destroy(two)
    }

    @Test
    fun bytesRoundTripThroughTheirOneCharacterForm() {
        val every = ByteArray(256) { it.toByte() }
        assertTrue(every.contentEquals(bytesOf(stringOf(every))))
    }

    private fun TestScope.cache(name: String): ManagedStapelCache = StapelCache(
        StapelCacheConfig(
            json = Json,
            scope = backgroundScope,
            clock = object : Clock {
                override fun now(): Instant = Instant.fromEpochMilliseconds(1_700_000_000_000L)
            },
            storeFactory = IndexedDbCacheStoreFactory(name),
        ),
    )

    private suspend fun databaseNames(): List<String> {
        val names = listDatabases().await<JsArray<JsString>>()
        return (0 until names.length).map { names[it].toString() }
    }
}

@JsFun("() => indexedDB.databases().then((all) => all.map((d) => d.name))")
private external fun listDatabases(): Promise<JsArray<JsString>>

@JsFun(
    """(name) => new Promise((ok, no) => {
        const r = indexedDB.open(name, 1);
        r.onupgradeneeded = () => {
            r.result.createObjectStore('entry', { keyPath: 'k' });
            r.result.createObjectStore('meta', { keyPath: 'k' });
        };
        r.onsuccess = () => {
            const db = r.result;
            const tx = db.transaction(['entry', 'meta'], 'readwrite');
            tx.objectStore('meta').put({ k: 'format', v: '999' });
            tx.objectStore('entry').put({ k: 'old\u001F', ns: 'old', p: '', h: 'x', f: 0, i: false });
            tx.oncomplete = () => { db.close(); ok(null); };
            tx.onerror = () => no(tx.error);
        };
        r.onerror = () => no(r.error);
    })""",
)
private external fun seedForeignFormat(name: String): Promise<JsAny?>

@JsFun(
    """(name) => new Promise((ok, no) => {
        const r = indexedDB.open(name, 7);
        r.onupgradeneeded = () => { r.result.createObjectStore('future', { keyPath: 'k' }); };
        r.onsuccess = () => { r.result.close(); ok(null); };
        r.onerror = () => no(r.error);
    })""",
)
private external fun seedNewerVersion(name: String): Promise<JsAny?>

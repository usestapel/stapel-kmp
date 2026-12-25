package stapel.cache

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.js.Promise

/**
 * Durable cache storage in the browser: one IndexedDB database per partition, named
 * `<name>/<partition>` (`stapel-cache/app`, `stapel-cache/u-<16 hex>`), with the object stores
 * `entry`, `meta`, `list_head`, `list_item` and `cursor`.
 *
 * The app opts in by passing this factory to the cache (`cacheIndexedDbModule()` binds it); nothing
 * is discovered. Every write call is one IndexedDB transaction, so a list change is seen whole or not
 * at all, also by another tab of the same origin. [destroy] closes the partition and deletes its
 * database. A database that cannot be used as found (a newer schema version, another store format)
 * is deleted and recreated empty and [onDiscarded] is told: the cache is disposable.
 *
 * Another tab deleting or upgrading a partition closes this tab's connection to it (IndexedDB's
 * `versionchange`); the next call reopens it. A handle closed or destroyed through this factory stays
 * closed and throws. IndexedDB itself finishes the transactions that run when a connection closes.
 *
 * Payloads are stored as strings of one character per byte (`U+0000`–`U+00FF`), which browsers keep
 * at one byte per character. The data is the origin's: it lives until the site's storage is cleared
 * or evicted under storage pressure (the browser's best-effort bucket).
 *
 * @param name the database name prefix; one factory per name. Tests use their own.
 * @param onDiscarded called when a partition's database was deleted and recreated empty.
 */
public class IndexedDbCacheStoreFactory(
    private val name: String = DEFAULT_NAME,
    private val onDiscarded: (partition: PartitionId, cause: Throwable) -> Unit = { _, _ -> },
) : CacheStoreFactory {
    private val lock = Mutex()
    private val open = mutableMapOf<PartitionId, Handle>()
    private val seen = mutableSetOf<PartitionId>()

    init {
        require(name.isNotEmpty() && '/' !in name) { "name must be non-empty and contain no '/'" }
    }

    /** Always `true`: IndexedDB keeps the data across reloads and browser restarts. */
    override val durable: Boolean get() = true

    /**
     * Opens the database of [partition] (creating it), recreating it empty when it cannot be used as
     * found. Handles are counted: the connection closes with the last [PartitionStores.close].
     */
    override suspend fun open(partition: PartitionId): PartitionStores = lock.withLock {
        val handle = open[partition] ?: Handle(partition, openChecked(partition)).also { open[partition] = it }
        handle.refs++
        seen += partition
        PartitionStores(
            entries = IndexedDbCacheStore(handle),
            lists = IndexedDbListStore(handle),
            close = { release(partition, handle) },
        )
    }

    /** Closes the partition's connection if open and deletes its database. */
    override suspend fun destroy(partition: PartitionId): Unit = lock.withLock {
        open.remove(partition)?.let { handle ->
            handle.closed = true
            idbClose(handle.db)
        }
        idbDelete(dbName(partition)).await<JsAny?>()
        seen -= partition
    }

    /**
     * Partitions that have a database. Where the browser cannot list databases
     * (`indexedDB.databases()` is missing), the partitions this factory opened.
     */
    override suspend fun listPartitions(): List<PartitionId> = lock.withLock {
        val names = idbDatabaseNames().await<JsArray<JsString>?>()
        val found = if (names == null) {
            seen.toList()
        } else {
            (0 until names.length).mapNotNull { i ->
                val db = names[i].toString()
                if (db.startsWith("$name/")) PartitionId.parse(db.substring(name.length + 1)) else null
            }
        }
        found.distinct().sortedBy { it.name }
    }

    private suspend fun release(partition: PartitionId, handle: Handle) = lock.withLock {
        handle.refs--
        if (handle.refs == 0 && open[partition] === handle) {
            open.remove(partition)
            handle.closed = true
            idbClose(handle.db)
        }
    }

    private fun dbName(partition: PartitionId): String = "$name/${partition.name}"

    private suspend fun openChecked(partition: PartitionId): JsAny {
        val dbName = dbName(partition)
        try {
            return verified(idbOpen(dbName, SCHEMA_VERSION).await())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            idbDelete(dbName).await<JsAny?>()
            onDiscarded(partition, e)
            return verified(idbOpen(dbName, SCHEMA_VERSION).await())
        }
    }

    /** Checks the store format of a freshly opened database (writes it into a new one). */
    private suspend fun verified(db: JsAny): JsAny {
        try {
            when (val format = idbGetMeta(db, FORMAT_KEY)) {
                null -> idbPutMeta(db, FORMAT_KEY, STORE_FORMAT.toString()).await<JsAny?>()
                STORE_FORMAT.toString() -> Unit
                else -> throw IllegalStateException("cache database store format $format, expected $STORE_FORMAT")
            }
            return db
        } catch (e: Throwable) {
            idbClose(db)
            throw e
        }
    }

    /** The connection of one partition, shared by its open stores. */
    internal inner class Handle(private val partition: PartitionId, var db: JsAny) {
        var refs: Int = 0

        /** Closed by this factory: a late call is refused instead of opening the database again. */
        var closed: Boolean = false

        /** The live connection: reopened when another tab's delete or upgrade closed it. */
        suspend fun connection(): JsAny {
            check(!closed) { "partition ${partition.name} is closed" }
            if (!idbIsClosed(db)) return db
            return lock.withLock {
                check(!closed) { "partition ${partition.name} is closed" }
                if (idbIsClosed(db)) db = openChecked(partition)
                db
            }
        }
    }

    /** Defaults. */
    public companion object {
        /** The database name prefix of the app's cache. */
        public const val DEFAULT_NAME: String = "stapel-cache"

        /** IndexedDB schema version: the object stores and indexes. */
        internal const val SCHEMA_VERSION: Int = 1

        internal const val FORMAT_KEY: String = "format"

        /**
         * Store format number (payload and key encoding); another number recreates the database.
         * 1: keys are `stapel-wire`'s `CacheKey.storageKey`, payloads one character per byte.
         */
        internal const val STORE_FORMAT: Int = 1
    }
}

/** [CacheStore] over the `entry` object store of one partition's database. */
internal class IndexedDbCacheStore(private val handle: IndexedDbCacheStoreFactory.Handle) : CacheStore {
    override suspend fun get(storageKey: String): StoredEntry? =
        idbGet(handle.connection(), ENTRY, storageKey).await<JsAny?>()?.let {
            StoredEntry(
                storageKey = str(it, "k")!!,
                namespace = str(it, "ns")!!,
                payload = bytesOf(str(it, "p")!!),
                schemaHash = str(it, "h")!!,
                fetchedAtMillis = num(it, "f").toLong(),
                invalidated = bool(it, "i"),
            )
        }

    override suspend fun put(entry: StoredEntry) {
        val row = entryRow(
            entry.storageKey, entry.namespace, stringOf(entry.payload), entry.schemaHash,
            entry.fetchedAtMillis.toDouble(), entry.invalidated,
        )
        idbPut(handle.connection(), ENTRY, row).await<JsAny?>()
    }

    override suspend fun delete(storageKey: String) {
        idbDeleteKey(handle.connection(), ENTRY, storageKey).await<JsAny?>()
    }

    override suspend fun markInvalidated(keyPrefix: String): Int =
        idbMarkInvalidated(handle.connection(), ENTRY, keyPrefix).await<JsNumber>().toInt()

    override suspend fun deletePrefix(keyPrefix: String): Int =
        idbDeletePrefix(handle.connection(), ENTRY, keyPrefix).await<JsNumber>().toInt()

    override suspend fun keys(keyPrefix: String): List<String> =
        strings(idbKeys(handle.connection(), ENTRY, keyPrefix).await())

    override suspend fun count(): Int = idbCount(handle.connection(), ENTRY).await<JsNumber>().toInt()

    override suspend fun clear() {
        idbClear(handle.connection(), ENTRY).await<JsAny?>()
    }
}

/**
 * [ListStore] over the `list_head`, `list_item` (rows keyed `[list, id]`, ordered by a `pos` index)
 * and `cursor` object stores; every call that writes is one transaction.
 */
internal class IndexedDbListStore(private val handle: IndexedDbCacheStoreFactory.Handle) : ListStore {
    override suspend fun head(storageKey: String): StoredListHead? =
        idbGet(handle.connection(), LIST_HEAD, storageKey).await<JsAny?>()?.let {
            StoredListHead(
                storageKey = str(it, "k")!!,
                namespace = str(it, "ns")!!,
                envelope = bytesOf(str(it, "env")!!),
                nextAnchor = str(it, "next"),
                prevAnchor = str(it, "prev"),
                hasNext = bool(it, "hn"),
                hasPrev = bool(it, "hp"),
                schemaHash = str(it, "h")!!,
                fetchedAtMillis = num(it, "f").toLong(),
                invalidated = bool(it, "i"),
            )
        }

    override suspend fun items(storageKey: String): List<StoredListItem> {
        val rows = idbItems(handle.connection(), storageKey).await<JsArray<JsAny>>()
        return (0 until rows.length).map { i ->
            val row = rows[i]!!
            StoredListItem(str(row, "id")!!, bytesOf(str(row, "p")!!))
        }
    }

    override suspend fun replace(head: StoredListHead, items: List<StoredListItem>) {
        val rows = LinkedHashMap<String, StoredListItem>()
        items.forEach { rows[it.itemId] = it }
        idbReplace(handle.connection(), headRow(head), itemArray(rows.values)).await<JsAny?>()
    }

    override suspend fun merge(head: StoredListHead, upserts: List<StoredListItem>, removedIds: Collection<String>) {
        val removed = newArray()
        removedIds.distinct().forEach { pushString(removed, it) }
        idbMerge(handle.connection(), headRow(head), itemArray(upserts), removed).await<JsAny?>()
    }

    override suspend fun delete(storageKey: String) {
        idbListDelete(handle.connection(), storageKey).await<JsAny?>()
    }

    override suspend fun markInvalidated(keyPrefix: String): Int =
        idbMarkInvalidated(handle.connection(), LIST_HEAD, keyPrefix).await<JsNumber>().toInt()

    override suspend fun deletePrefix(keyPrefix: String): Int =
        idbListDeletePrefix(handle.connection(), keyPrefix).await<JsNumber>().toInt()

    override suspend fun keys(keyPrefix: String): List<String> =
        strings(idbKeys(handle.connection(), LIST_HEAD, keyPrefix).await())

    override suspend fun readCursor(storageKey: String): Long? =
        idbGet(handle.connection(), CURSOR, storageKey).await<JsAny?>()?.let { str(it, "v")!!.toLong() }

    override suspend fun writeCursor(storageKey: String, value: Long) {
        idbPut(handle.connection(), CURSOR, cursorRow(storageKey, value.toString())).await<JsAny?>()
    }

    override suspend fun clear() {
        idbListClear(handle.connection()).await<JsAny?>()
    }

    private fun headRow(head: StoredListHead): JsAny = listHeadRow(
        head.storageKey, head.namespace, stringOf(head.envelope), head.nextAnchor, head.prevAnchor,
        head.hasNext, head.hasPrev, head.schemaHash, head.fetchedAtMillis.toDouble(), head.invalidated,
    )

    private fun itemArray(items: Collection<StoredListItem>): JsAny {
        val array = newArray()
        items.forEach { pushItem(array, it.itemId, stringOf(it.payload)) }
        return array
    }
}

private const val ENTRY = "entry"
private const val LIST_HEAD = "list_head"
private const val CURSOR = "cursor"

/** Bytes as one character per byte, `U+0000`–`U+00FF`. */
internal fun stringOf(bytes: ByteArray): String {
    val chars = CharArray(bytes.size)
    for (i in bytes.indices) chars[i] = (bytes[i].toInt() and 0xFF).toChar()
    return chars.concatToString()
}

/** The inverse of [stringOf]. */
internal fun bytesOf(text: String): ByteArray = ByteArray(text.length) { text[it].code.toByte() }

private fun strings(array: JsArray<JsString>): List<String> = (0 until array.length).map { array[it].toString() }

// --- IndexedDB, in one place: every operation is one transaction, awaited until it completes. ---

private const val IDB_LIB = """() => {
  const req = (r) => new Promise((ok, no) => { r.onsuccess = () => ok(r.result); r.onerror = () => no(r.error); });
  const done = (tx) => new Promise((ok, no) => {
    tx.oncomplete = () => ok(null);
    tx.onerror = () => no(tx.error);
    tx.onabort = () => no(tx.error || new DOMException('transaction aborted', 'AbortError'));
  });
  const next = (p) => {
    let s = p;
    while (s.length && s.charCodeAt(s.length - 1) === 0xFFFF) s = s.slice(0, -1);
    return s.length ? s.slice(0, -1) + String.fromCharCode(s.charCodeAt(s.length - 1) + 1) : null;
  };
  const range = (p) => {
    if (p === '') return null;
    const upper = next(p);
    return upper === null ? IDBKeyRange.lowerBound(p) : IDBKeyRange.bound(p, upper, false, true);
  };
  const itemRange = (p) => {
    if (p === '') return null;
    const upper = next(p);
    return upper === null ? IDBKeyRange.lowerBound([p]) : IDBKeyRange.bound([p], [upper], false, true);
  };
  const rowsOf = (k) => IDBKeyRange.bound([k], [k, []]);
  const byPos = (k) => IDBKeyRange.bound([k, -Infinity], [k, Infinity]);
  const each = (source, query, direction, visit) => new Promise((ok, no) => {
    const r = source.openCursor(query, direction);
    r.onsuccess = () => { const c = r.result; if (!c) { ok(null); return; } if (visit(c) !== false) c.continue(); else ok(null); };
    r.onerror = () => no(r.error);
  });
  const delRange = (store, query) => query === null ? store.clear() : store.delete(query);
  return {
    open: (name, version) => new Promise((ok, no) => {
      const r = indexedDB.open(name, version);
      r.onupgradeneeded = () => {
        const db = r.result;
        const has = (n) => db.objectStoreNames.contains(n);
        if (!has('entry')) db.createObjectStore('entry', { keyPath: 'k' });
        if (!has('meta')) db.createObjectStore('meta', { keyPath: 'k' });
        if (!has('list_head')) db.createObjectStore('list_head', { keyPath: 'k' });
        if (!has('list_item')) db.createObjectStore('list_item', { keyPath: ['l', 'id'] }).createIndex('pos', ['l', 'pos']);
        if (!has('cursor')) db.createObjectStore('cursor', { keyPath: 'k' });
      };
      r.onsuccess = () => {
        const db = r.result;
        db.onversionchange = () => { db.__stapelClosed = true; db.close(); };
        db.onclose = () => { db.__stapelClosed = true; };
        ok(db);
      };
      r.onerror = () => no(r.error);
    }),
    close: (db) => { db.__stapelClosed = true; db.close(); },
    closed: (db) => db.__stapelClosed === true,
    remove: (name) => new Promise((ok, no) => {
      const r = indexedDB.deleteDatabase(name);
      r.onsuccess = () => ok(null);
      r.onerror = () => no(r.error);
    }),
    names: async () => {
      if (typeof indexedDB.databases !== 'function') return null;
      return (await indexedDB.databases()).map((d) => d.name);
    },
    get: async (db, store, k) => (await req(db.transaction(store).objectStore(store).get(k))) ?? null,
    put: (db, store, row) => { const tx = db.transaction(store, 'readwrite'); tx.objectStore(store).put(row); return done(tx); },
    del: (db, store, k) => { const tx = db.transaction(store, 'readwrite'); tx.objectStore(store).delete(k); return done(tx); },
    keys: (db, store, p) => req(db.transaction(store).objectStore(store).getAllKeys(range(p))),
    count: (db, store) => req(db.transaction(store).objectStore(store).count()),
    clear: (db, store) => { const tx = db.transaction(store, 'readwrite'); tx.objectStore(store).clear(); return done(tx); },
    mark: async (db, store, p) => {
      const tx = db.transaction(store, 'readwrite');
      let n = 0;
      await each(tx.objectStore(store), range(p), 'next', (c) => { const v = c.value; v.i = true; c.update(v); n++; });
      await done(tx);
      return n;
    },
    deletePrefix: async (db, store, p) => {
      const tx = db.transaction(store, 'readwrite');
      const s = tx.objectStore(store);
      const n = await req(s.count(range(p)));
      delRange(s, range(p));
      await done(tx);
      return n;
    },
    items: (db, k) => req(db.transaction('list_item').objectStore('list_item').index('pos').getAll(byPos(k))),
    replace: (db, head, items) => {
      const tx = db.transaction(['list_head', 'list_item'], 'readwrite');
      const rows = tx.objectStore('list_item');
      tx.objectStore('list_head').put(head);
      rows.delete(rowsOf(head.k));
      items.forEach((it, i) => rows.put({ l: head.k, id: it.id, pos: i, p: it.p }));
      return done(tx);
    },
    merge: async (db, head, upserts, removed) => {
      const tx = db.transaction(['list_head', 'list_item'], 'readwrite');
      const finished = done(tx);
      const rows = tx.objectStore('list_item');
      tx.objectStore('list_head').put(head);
      let pos = -1;
      await each(rows.index('pos'), byPos(head.k), 'prev', (c) => { pos = c.value.pos; return false; });
      for (const it of upserts) {
        const found = await req(rows.get([head.k, it.id]));
        if (found) { found.p = it.p; rows.put(found); } else rows.put({ l: head.k, id: it.id, pos: ++pos, p: it.p });
      }
      for (const id of removed) rows.delete([head.k, id]);
      return finished;
    },
    listDelete: (db, k) => {
      const tx = db.transaction(['list_head', 'list_item', 'cursor'], 'readwrite');
      tx.objectStore('list_item').delete(rowsOf(k));
      tx.objectStore('list_head').delete(k);
      tx.objectStore('cursor').delete(k);
      return done(tx);
    },
    listDeletePrefix: async (db, p) => {
      const tx = db.transaction(['list_head', 'list_item', 'cursor'], 'readwrite');
      const heads = tx.objectStore('list_head');
      const n = await req(heads.count(range(p)));
      delRange(tx.objectStore('list_item'), itemRange(p));
      delRange(tx.objectStore('cursor'), range(p));
      delRange(heads, range(p));
      await done(tx);
      return n;
    },
    listClear: (db) => {
      const tx = db.transaction(['list_head', 'list_item', 'cursor'], 'readwrite');
      ['list_head', 'list_item', 'cursor'].forEach((s) => tx.objectStore(s).clear());
      return done(tx);
    },
  };
}"""

@JsFun(IDB_LIB)
private external fun createIdbLib(): JsAny

private val lib: JsAny by lazy { createIdbLib() }

@JsFun("(lib, name, version) => lib.open(name, version)")
private external fun libOpen(lib: JsAny, name: String, version: Int): Promise<JsAny>

private fun idbOpen(name: String, version: Int): Promise<JsAny> = libOpen(lib, name, version)

@JsFun("(lib, db) => lib.close(db)")
private external fun libClose(lib: JsAny, db: JsAny)

private fun idbClose(db: JsAny) = libClose(lib, db)

@JsFun("(lib, db) => lib.closed(db)")
private external fun libClosed(lib: JsAny, db: JsAny): Boolean

private fun idbIsClosed(db: JsAny): Boolean = libClosed(lib, db)

@JsFun("(lib, name) => lib.remove(name)")
private external fun libRemove(lib: JsAny, name: String): Promise<JsAny?>

private fun idbDelete(name: String): Promise<JsAny?> = libRemove(lib, name)

@JsFun("(lib) => lib.names()")
private external fun libNames(lib: JsAny): Promise<JsArray<JsString>?>

private fun idbDatabaseNames(): Promise<JsArray<JsString>?> = libNames(lib)

@JsFun("(lib, db, store, k) => lib.get(db, store, k)")
private external fun libGet(lib: JsAny, db: JsAny, store: String, key: String): Promise<JsAny?>

private fun idbGet(db: JsAny, store: String, key: String): Promise<JsAny?> = libGet(lib, db, store, key)

@JsFun("(lib, db, store, row) => lib.put(db, store, row)")
private external fun libPut(lib: JsAny, db: JsAny, store: String, row: JsAny): Promise<JsAny?>

private fun idbPut(db: JsAny, store: String, row: JsAny): Promise<JsAny?> = libPut(lib, db, store, row)

@JsFun("(lib, db, store, k) => lib.del(db, store, k)")
private external fun libDel(lib: JsAny, db: JsAny, store: String, key: String): Promise<JsAny?>

private fun idbDeleteKey(db: JsAny, store: String, key: String): Promise<JsAny?> = libDel(lib, db, store, key)

@JsFun("(lib, db, store, p) => lib.keys(db, store, p)")
private external fun libKeys(lib: JsAny, db: JsAny, store: String, prefix: String): Promise<JsArray<JsString>>

private fun idbKeys(db: JsAny, store: String, prefix: String): Promise<JsArray<JsString>> = libKeys(lib, db, store, prefix)

@JsFun("(lib, db, store) => lib.count(db, store)")
private external fun libCount(lib: JsAny, db: JsAny, store: String): Promise<JsNumber>

private fun idbCount(db: JsAny, store: String): Promise<JsNumber> = libCount(lib, db, store)

@JsFun("(lib, db, store) => lib.clear(db, store)")
private external fun libClear(lib: JsAny, db: JsAny, store: String): Promise<JsAny?>

private fun idbClear(db: JsAny, store: String): Promise<JsAny?> = libClear(lib, db, store)

@JsFun("(lib, db, store, p) => lib.mark(db, store, p)")
private external fun libMark(lib: JsAny, db: JsAny, store: String, prefix: String): Promise<JsNumber>

private fun idbMarkInvalidated(db: JsAny, store: String, prefix: String): Promise<JsNumber> = libMark(lib, db, store, prefix)

@JsFun("(lib, db, store, p) => lib.deletePrefix(db, store, p)")
private external fun libDeletePrefix(lib: JsAny, db: JsAny, store: String, prefix: String): Promise<JsNumber>

private fun idbDeletePrefix(db: JsAny, store: String, prefix: String): Promise<JsNumber> = libDeletePrefix(lib, db, store, prefix)

@JsFun("(lib, db, k) => lib.items(db, k)")
private external fun libItems(lib: JsAny, db: JsAny, key: String): Promise<JsArray<JsAny>>

private fun idbItems(db: JsAny, key: String): Promise<JsArray<JsAny>> = libItems(lib, db, key)

@JsFun("(lib, db, head, items) => lib.replace(db, head, items)")
private external fun libReplace(lib: JsAny, db: JsAny, head: JsAny, items: JsAny): Promise<JsAny?>

private fun idbReplace(db: JsAny, head: JsAny, items: JsAny): Promise<JsAny?> = libReplace(lib, db, head, items)

@JsFun("(lib, db, head, upserts, removed) => lib.merge(db, head, upserts, removed)")
private external fun libMerge(lib: JsAny, db: JsAny, head: JsAny, upserts: JsAny, removed: JsAny): Promise<JsAny?>

private fun idbMerge(db: JsAny, head: JsAny, upserts: JsAny, removed: JsAny): Promise<JsAny?> =
    libMerge(lib, db, head, upserts, removed)

@JsFun("(lib, db, k) => lib.listDelete(db, k)")
private external fun libListDelete(lib: JsAny, db: JsAny, key: String): Promise<JsAny?>

private fun idbListDelete(db: JsAny, key: String): Promise<JsAny?> = libListDelete(lib, db, key)

@JsFun("(lib, db, p) => lib.listDeletePrefix(db, p)")
private external fun libListDeletePrefix(lib: JsAny, db: JsAny, prefix: String): Promise<JsNumber>

private fun idbListDeletePrefix(db: JsAny, prefix: String): Promise<JsNumber> = libListDeletePrefix(lib, db, prefix)

@JsFun("(lib, db) => lib.listClear(db)")
private external fun libListClear(lib: JsAny, db: JsAny): Promise<JsAny?>

private fun idbListClear(db: JsAny): Promise<JsAny?> = libListClear(lib, db)

private suspend fun idbGetMeta(db: JsAny, key: String): String? =
    idbGet(db, "meta", key).await<JsAny?>()?.let { str(it, "v") }

private fun idbPutMeta(db: JsAny, key: String, value: String): Promise<JsAny?> = idbPut(db, "meta", cursorRow(key, value))

// --- rows ---

@JsFun("(k, ns, p, h, f, i) => ({ k, ns, p, h, f, i })")
private external fun entryRow(k: String, ns: String, p: String, h: String, f: Double, i: Boolean): JsAny

@JsFun("(k, ns, env, next, prev, hn, hp, h, f, i) => ({ k, ns, env, next, prev, hn, hp, h, f, i })")
private external fun listHeadRow(
    k: String, ns: String, env: String, next: String?, prev: String?, hn: Boolean, hp: Boolean, h: String, f: Double, i: Boolean,
): JsAny

@JsFun("(k, v) => ({ k, v })")
private external fun cursorRow(k: String, v: String): JsAny

@JsFun("() => []")
private external fun newArray(): JsAny

@JsFun("(a, id, p) => { a.push({ id, p }); }")
private external fun pushItem(array: JsAny, id: String, payload: String)

@JsFun("(a, s) => { a.push(s); }")
private external fun pushString(array: JsAny, value: String)

@JsFun("(o, n) => { const v = o[n]; return typeof v === 'string' ? v : null; }")
private external fun str(row: JsAny, name: String): String?

@JsFun("(o, n) => Number(o[n])")
private external fun num(row: JsAny, name: String): Double

@JsFun("(o, n) => o[n] === true")
private external fun bool(row: JsAny, name: String): Boolean

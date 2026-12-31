package stapel.push

import kotlinx.coroutines.async
import kotlinx.coroutines.await
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.yield
import kotlinx.coroutines.test.runTest
import stapel.runtime.PlatformContext
import stapel.runtime.defaultDispatchers
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

@JsFun("() => { localStorage.clear(); if (globalThis.__setItem) { Storage.prototype.setItem = globalThis.__setItem; delete globalThis.__setItem; } }")
private external fun clearStorage()

/** Every `localStorage.setItem` after the first [allowed] throws, as a full quota does. */
@JsFun(
    """(allowed) => {
        const original = globalThis.__setItem || Storage.prototype.setItem;
        globalThis.__setItem = original;
        let left = allowed;
        Storage.prototype.setItem = function (k, v) {
            if (left-- <= 0) throw new DOMException('quota', 'QuotaExceededError');
            return original.call(this, k, v);
        };
    }""",
)
private external fun quotaAfter(allowed: Int)

/** Another tab's write as this page sees it: the `storage` event for [key] (the browser fires it only in other tabs). */
@JsFun("(key) => { dispatchEvent(new StorageEvent('storage', { key: key })); }")
private external fun anotherTabWrote(key: String)

/**
 * A stand-in for `navigator.locks`: one exclusive lock at a time, granted in request order, every request,
 * grant and release journalled (with what [note] adds) in `globalThis.__lockLog`.
 */
@JsFun(
    """() => {
        const log = globalThis.__lockLog = [];
        const queue = [];
        let held = false;
        const next = () => {
            if (held || queue.length === 0) return;
            held = true;
            const item = queue.shift();
            log.push('grant ' + item.name);
            item.run().finally(() => { log.push('release ' + item.name); held = false; next(); });
        };
        return {
            request: (name, options, callback) => new Promise((resolve) => {
                log.push('request ' + name + ' ' + options.mode);
                queue.push({ name: name, run: () => Promise.resolve(callback()).then(resolve) });
                next();
            }),
        };
    }""",
)
private external fun standInLocks(): JsAny

/**
 * A lock manager that never grants (a holder that never releases), in a page without `AbortSignal.timeout`:
 * `globalThis.__lateGrant()` grants the waiting request afterwards and tells whether it was released at once.
 */
@JsFun(
    """() => {
        globalThis.__savedTimeout = AbortSignal.timeout;
        AbortSignal.timeout = undefined;
        let waiting = null;
        globalThis.__lateGrant = () => new Promise((done) => {
            if (!waiting) { done('no request'); return; }
            let released = false;
            Promise.resolve(waiting()).then(() => { released = true; });
            setTimeout(() => done(released ? 'released' : 'held'), 50);
        });
        return { request: (name, options, callback) => new Promise((resolve) => { waiting = () => Promise.resolve(callback()).then(resolve); }) };
    }""",
)
private external fun stuckLocksWithoutAbortTimeout(): JsAny

@JsFun("() => { AbortSignal.timeout = globalThis.__savedTimeout; }")
private external fun restoreAbortTimeout()

@JsFun("() => globalThis.__lateGrant()")
private external fun lateGrant(): kotlin.js.Promise<JsString>

/** A lock manager whose every request fails, as one that is not granted in time. */
@JsFun("() => ({ request: () => Promise.reject(new DOMException('aborted', 'AbortError')) })")
private external fun failingLocks(): JsAny

@JsFun("(text) => { globalThis.__lockLog.push(text); }")
private external fun note(text: String)

@JsFun("() => globalThis.__lockLog.join('|')")
private external fun lockLog(): String

/** The browser's [PushStore] and [PushOfferStore] in Chrome's `localStorage`. */
class BrowserPushStoreTest {
    @AfterTest
    fun clean() = clearStorage()

    private fun store() = platformPushStore(PlatformContext(), defaultDispatchers())

    @Test
    fun aRecordRoundTrips() = runTest {
        val record = PushRecord(
            enabled = true, optedOut = setOf("bob", "a\"b\\c"), offered = setOf("alice"), registeredFingerprint = "fp", registeredAccount = "alice",
            installationOptedOut = true,
            refusedTimeZone = RefusedValue("Mars/Olympus", Instant.fromEpochMilliseconds(1_800_000_000_000), "1.2 (3)"),
            refusedLocale = RefusedValue("xx", Instant.fromEpochMilliseconds(1_800_000_000_001), null),
            sessionAccount = "alice", tokenDeletionOwed = true,
        )
        store().save(record)
        assertEquals(record, store().load())
        assertEquals(PushRecord(), PushRecord().also { clearStorage() }.let { store().load() })
    }

    @Test
    fun aRecordOfAnEarlierBuildReadsAsNoSessionEvidence() {
        val earlier = decodeRecord("""{"enabled":true,"optedOut":[],"offered":[],"fingerprint":"fp","account":"alice"}""")
        assertEquals(PushRecord(enabled = true, registeredFingerprint = "fp", registeredAccount = "alice"), earlier)
    }

    @Test
    fun aWriteThatFailsMidwayNeverLeavesHalfARecord() = runTest {
        val before = PushRecord(enabled = false, optedOut = setOf("alice"), offered = setOf("alice"))
        store().save(before)
        // One write lands, the rest fail (the quota ran out mid-save).
        quotaAfter(1)
        val after = PushRecord(enabled = true, registeredFingerprint = "fp", registeredAccount = "bob")
        val writer = store()
        writer.save(after)
        val reread = store().load()
        assertEquals(true, reread == before || reread == after, "half of each record was stored: $reread")
        // Nothing lands: the previous record stays whole on disk, the page keeps the new one in memory.
        clearStorage()
        store().save(before)
        quotaAfter(0)
        val failing = store()
        failing.save(after)
        assertEquals(before, store().load())
        assertEquals(after, failing.load())
    }

    @Test
    fun anotherTabsWriteOfTheRecordIsAChange() = runTest {
        val store = store()
        val change = async { store.changes.first() }
        repeat(5) { yield() }
        anotherTabWrote("stapel.push.offers")
        repeat(5) { yield() }
        assertEquals(false, change.isCompleted, "another key is not the record")
        anotherTabWrote(KEY_RECORD)
        change.await()
    }

    @Test
    fun twoTabsUpdatingAtOnceTakeTurnsUnderTheRecordsLock() = runTest {
        val locks = standInLocks()
        val tab1 = BrowserPushStore { locks }
        val tab2 = BrowserPushStore { locks }
        val first = async { tab1.update { note("change 1"); it.copy(optedOut = it.optedOut + "alice") } }
        val second = async { tab2.update { note("change 2"); it.copy(optedOut = it.optedOut + "bob") } }
        first.await()
        second.await()
        assertEquals(setOf("alice", "bob"), store().load().optedOut)
        val log = lockLog().split('|')
        assertEquals(listOf("request $LOCK_NAME exclusive", "request $LOCK_NAME exclusive"), log.filter { it.startsWith("request") }, "$log")
        assertEquals(
            listOf("grant $LOCK_NAME", "change 1", "release $LOCK_NAME", "grant $LOCK_NAME", "change 2"),
            log.filterNot { it.startsWith("request") }.take(5),
            "the read-change-write ran outside the lock or overlapped: $log",
        )
    }

    @Test
    fun withoutALockTheUpdateStillRuns() = runTest {
        assertEquals(setOf("alice"), BrowserPushStore { null }.update { it.copy(optedOut = setOf("alice")) }.optedOut)
        assertEquals(setOf("alice", "bob"), BrowserPushStore { failingLocks() }.update { it.copy(optedOut = it.optedOut + "bob") }.optedOut)
        // The browser's own Web Locks (Chrome has them).
        assertEquals(setOf("alice", "bob", "carol"), store().update { it.copy(optedOut = it.optedOut + "carol") }.optedOut)
        assertEquals(setOf("alice", "bob", "carol"), store().load().optedOut)
    }

    @Test
    fun withoutAbortSignalTimeoutALockNeverGrantedIsGivenUpOnAfterTheWait() = kotlinx.coroutines.test.runTest(timeout = kotlin.time.Duration.parse("20s")) {
        val locks = stuckLocksWithoutAbortTimeout()
        try {
            val updated = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                kotlinx.coroutines.withTimeout(LOCK_WAIT_MS + 3_000L) { BrowserPushStore { locks }.update { it.copy(optedOut = setOf("alice")) } }
            }
            assertEquals(setOf("alice"), updated.optedOut, "the update waited for the lock without end")
            assertEquals("released", lateGrant().await<JsString>().toString(), "a lock granted after the wait was kept")
        } finally {
            restoreAbortTimeout()
        }
    }

    @Test
    fun offerAnswersRoundTrip() = runTest {
        val offers = platformPushOfferStore(PlatformContext(), defaultDispatchers())
        offers.save(mapOf("Push:alice" to 42L, "Install:bob" to Long.MAX_VALUE))
        assertEquals(mapOf("Push:alice" to 42L, "Install:bob" to Long.MAX_VALUE), platformPushOfferStore(PlatformContext(), defaultDispatchers()).load())
    }
}

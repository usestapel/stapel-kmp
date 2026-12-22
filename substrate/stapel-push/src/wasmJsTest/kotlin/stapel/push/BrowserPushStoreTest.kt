package stapel.push

import kotlinx.coroutines.async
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
        )
        store().save(record)
        assertEquals(record, store().load())
        assertEquals(PushRecord(), PushRecord().also { clearStorage() }.let { store().load() })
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
    fun offerAnswersRoundTrip() = runTest {
        val offers = platformPushOfferStore(PlatformContext(), defaultDispatchers())
        offers.save(mapOf("Push:alice" to 42L, "Install:bob" to Long.MAX_VALUE))
        assertEquals(mapOf("Push:alice" to 42L, "Install:bob" to Long.MAX_VALUE), platformPushOfferStore(PlatformContext(), defaultDispatchers()).load())
    }
}

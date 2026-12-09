package stapel.cache.testing

import kotlinx.coroutines.test.runTest
import stapel.cache.IndexedDbCacheStoreFactory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** The browser's durable store passes the same suites as the memory store and Room (in Chrome). */
class IndexedDbContractTest {
    private fun fresh() = IndexedDbCacheStoreFactory("stapel-contract-" + Random.nextLong().toULong().toString(16))

    @Test
    fun indexedDbStorePassesTheContract() = runTest {
        assertEquals(CacheStoreContract.caseNames.size, CacheStoreContract.verify { fresh() })
    }

    @Test
    fun indexedDbListStorePassesTheListContract() = runTest {
        assertEquals(ListStoreContract.caseNames.size, ListStoreContract.verify { fresh() })
    }
}

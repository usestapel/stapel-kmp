package stapel.cache.di

import org.koin.core.module.Module
import org.koin.dsl.module
import stapel.cache.CacheStoreFactory
import stapel.cache.IndexedDbCacheStoreFactory
import stapel.cache.MemoryCacheStoreFactory

/**
 * Binds the browser's durable [CacheStoreFactory] (`cacheModule()` picks it up): IndexedDB, one
 * database per partition under [name]. The web counterpart of `cacheRoomModule()`; pass it to
 * `stapelApp { offline(cacheIndexedDbModule()) }`. Where the page has no IndexedDB (a browser that
 * turned storage off) it binds the memory store, and the cache reports itself degraded.
 *
 * @param name the database name prefix.
 */
public fun cacheIndexedDbModule(name: String = IndexedDbCacheStoreFactory.DEFAULT_NAME): Module = module {
    single<CacheStoreFactory> {
        if (hasIndexedDb()) IndexedDbCacheStoreFactory(name) else MemoryCacheStoreFactory()
    }
}

@JsFun("() => { try { return typeof indexedDB !== 'undefined' && indexedDB !== null; } catch (e) { return false; } }")
private external fun hasIndexedDb(): Boolean

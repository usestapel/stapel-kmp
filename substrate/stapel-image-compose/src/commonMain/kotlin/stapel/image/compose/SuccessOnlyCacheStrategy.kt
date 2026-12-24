@file:OptIn(coil3.annotation.ExperimentalCoilApi::class)

package stapel.image.compose

import coil3.network.CacheStrategy
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.request.Options

/**
 * Coil's default also stores 404, 410 and other error responses and answers from them without asking again. Only a
 * picture is stored here, and an error already on disk is asked for again.
 */
internal object SuccessOnlyCacheStrategy : CacheStrategy {
    override suspend fun read(cacheResponse: NetworkResponse, networkRequest: NetworkRequest, options: Options): CacheStrategy.ReadResult =
        if (cacheResponse.isSuccess()) {
            CacheStrategy.DEFAULT.read(cacheResponse, networkRequest, options)
        } else {
            CacheStrategy.ReadResult(networkRequest)
        }

    override suspend fun write(
        cacheResponse: NetworkResponse?,
        networkRequest: NetworkRequest,
        networkResponse: NetworkResponse,
        options: Options,
    ): CacheStrategy.WriteResult =
        if (networkResponse.isSuccess()) {
            CacheStrategy.DEFAULT.write(cacheResponse, networkRequest, networkResponse, options)
        } else {
            CacheStrategy.WriteResult.DISABLED
        }

    private fun NetworkResponse.isSuccess(): Boolean = code in 200..299 || code == 304
}

package stapel.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import stapel.result.StapelResult
import stapel.runtime.NetworkStatus
import stapel.runtime.PlatformContext
import stapel.runtime.platformConnectivity
import stapel.wire.AuthRequirement
import stapel.wire.OperationCall
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.minutes

/** The desktop's own [stapel.runtime.Connectivity], which knows only what requests report. */
class DesktopConnectivityTest {
    private val read = spec<Unit, Me>(auth = AuthRequirement.None, success = mapOf(200 to Me.serializer()))

    @Test
    fun aClosedKeptConnectionIsNotAnOfflineDevice(): Unit = runBlocking(Dispatchers.IO) {
        for (kept in 1..4) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val connectivity = platformConnectivity(PlatformContext(), scope)
            ClosingServer(kept, CloseBy.Fin).use { server ->
                okHttpTransport(CertificatePins.None, connections = ConnectionPolicy(1.minutes, 1.minutes)).use { wire ->
                    val api = StapelTransport(deps(testEnvironment("${server.base}/"), connectivity = connectivity), transport = wire)
                    (1..kept).map { async { api.execute(read, OperationCall()) } }.awaitAll()
                    server.awaitIdleClose()
                    assertIs<StapelResult.Ok<*>>(api.execute(read, OperationCall()), "$kept kept")
                    assertIs<NetworkStatus.Online>(connectivity.status.value)
                }
            }
            scope.cancel()
        }
    }
}

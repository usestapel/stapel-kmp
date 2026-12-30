package stapel.network

import okhttp3.Call
import okhttp3.Connection
import okhttp3.ConnectionPool
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.WeakHashMap
import java.util.concurrent.TimeUnit
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** OkHttp's own number of idle connections. */
private const val MAX_IDLE = 5

/**
 * A pool of this client's own, by [policy]:
 *
 * - an idle connection is closed after [ConnectionPolicy.keepIdle];
 * - when an exchange fails, every idle one is closed: whatever closed that one has probably closed the others;
 * - a write that was given an HTTP/1 connection idle for longer than [ConnectionPolicy.keepIdleForWrites] is refused it
 *   before a byte is written, that connection is closed, and the write takes the next one or opens its own;
 * - after a sleep of the device, which only [clock] sees (the pool's timer stands still), every idle one is closed;
 * - OkHttp sends a request again by itself when a 503 says `Retry-After: 0`, a write too: that header is not shown to it.
 *
 * All of it runs on OkHttp's threads: closing a TLS socket writes to it.
 */
internal fun OkHttpClient.Builder.keepConnections(policy: ConnectionPolicy, clock: Clock?) {
    val keep = policy.keepIdle
    val pool = if (keep == Duration.ZERO) {
        ConnectionPool(0, 1, TimeUnit.NANOSECONDS)
    } else {
        ConnectionPool(MAX_IDLE, keep.inWholeNanoseconds, TimeUnit.NANOSECONDS)
    }
    connectionPool(pool)
    val releases = Releases(clock)
    eventListenerFactory { ExchangeWatch(releases, onFailure = pool::evictAll) }
    addInterceptor { chain ->
        if (releases.timeJumped()) pool.evictAll()
        chain.proceedPastRefusals(pool)
    }
    addNetworkInterceptor { chain ->
        val connection = chain.connection()
        if (connection != null && !chain.request().isRead() && connection.protocol().isHttp1()) {
            val idle = releases.idle(connection)
            if (idle != null && idle > policy.keepIdleForWrites) throw IdleTooLong()
        }
        chain.proceed(chain.request()).withoutInvitationToRepeat()
    }
}

private fun Response.withoutInvitationToRepeat(): Response =
    if (code == 503 && header("Retry-After")?.toIntOrNull() == 0) newBuilder().removeHeader("Retry-After").build() else this

/** Each refusal closed the connection it was about, so the next round gets another one or a new one. */
private fun Interceptor.Chain.proceedPastRefusals(pool: ConnectionPool): Response {
    var refusals = 0
    while (true) {
        try {
            return proceed(request())
        } catch (e: IdleTooLong) {
            // More than the pool holds: other calls keep giving old ones back.
            if (++refusals >= MAX_IDLE) pool.evictAll()
            if (refusals > 2 * MAX_IDLE) throw e
        }
    }
}

private fun Request.isRead(): Boolean = method == "GET" || method == "HEAD"

private fun Protocol.isHttp1(): Boolean = this == Protocol.HTTP_1_1 || this == Protocol.HTTP_1_0

/** Nothing was written: the connection given to a write had been idle too long. Carries no stack. */
private class IdleTooLong : IOException("the kept connection was idle too long for a write") {
    override fun fillInStackTrace(): Throwable = this
}

/** When each connection was last given back, and by both clocks when any was. */
private class Releases(private val clock: Clock?) {
    private val at = WeakHashMap<Connection, TimeMark>()
    private var last: Pair<TimeMark, Instant>? = null

    @Synchronized
    fun released(connection: Connection) {
        val now = TimeSource.Monotonic.markNow()
        at[connection] = now
        last = clock?.let { now to it.now() }
    }

    /** How long [connection] was idle before this use; null for a new one. */
    @Synchronized
    fun idle(connection: Connection): Duration? = at[connection]?.elapsedNow()

    /** Whether the wall clock ran away from the monotonic one since the last use (the device slept), or was set back. */
    @Synchronized
    fun timeJumped(): Boolean {
        val (mark, instant) = last ?: return false
        val wall = clock!!.now() - instant
        return wall.isNegative() || wall - mark.elapsedNow() > JUMP
    }
}

private val JUMP = 1.seconds

/** What OkHttp saw of a failed exchange, attached to its exception. Carries no stack. */
internal class ExchangeSeen(
    /** Whether it had a connection kept from an earlier exchange; null when it had none. */
    val reused: Boolean?,
    /** Whether writing the request began. */
    val written: Boolean,
) : Throwable(null, null, false, false)

private class ExchangeWatch(private val releases: Releases, private val onFailure: () -> Unit) : EventListener() {
    // A connection attempt reports from a thread of its own.
    @Volatile private var connecting = false
    @Volatile private var reused: Boolean? = null
    @Volatile private var written = false

    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
        connecting = true
    }

    override fun connectionAcquired(call: Call, connection: Connection) {
        reused = !connecting
    }

    override fun connectionReleased(call: Call, connection: Connection) = releases.released(connection)

    override fun requestHeadersStart(call: Call) {
        written = true
    }

    override fun callFailed(call: Call, ioe: IOException) {
        // Cancelled by the app: the connections did nothing wrong.
        if (call.isCanceled()) return
        ioe.addSuppressed(ExchangeSeen(reused, written))
        onFailure()
    }
}

package stapel.realtime

import io.ktor.client.HttpClient
import io.ktor.client.plugins.ResponseException
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException

/**
 * [RealtimeTransport] over a Ktor [HttpClient] that has the `WebSockets` plugin installed. Use
 * [platformRealtimeTransport] for the platform engine; this constructor is for an app that already owns a
 * configured client (certificate pinning, a proxy). Over Ktor's Darwin engine a refused upgrade arrives
 * without its HTTP status and is reported as [SocketOpen.Failed] (retried with backoff, never refreshed):
 * on iOS prefer [platformRealtimeTransport].
 */
public class KtorRealtimeTransport(private val client: HttpClient) : RealtimeTransport {
    override suspend fun open(request: SocketRequest): SocketOpen {
        val session = try {
            client.webSocketSession(request.url) {
                request.headers.forEach { (name, value) -> headers.append(name, value) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val status = handshakeStatus(e)
            return if (status != null) SocketOpen.Rejected(status) else SocketOpen.Failed(e::class.simpleName)
        }
        return SocketOpen.Opened(KtorSocket(session))
    }
}

private class KtorSocket(private val session: DefaultClientWebSocketSession) : RealtimeSocket {
    override suspend fun receive(): SocketEvent {
        while (true) {
            val frame = session.incoming.receiveCatching().getOrNull() ?: break
            when (frame) {
                is Frame.Text -> return SocketEvent.Text(frame.readText())
                is Frame.Binary -> return SocketEvent.Text(frame.data.decodeToString())
                else -> continue
            }
        }
        val reason = try {
            session.closeReason.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        return SocketEvent.Closed(reason?.code?.toInt(), reason?.message?.takeIf { it.isNotEmpty() })
    }

    override suspend fun send(text: String): Boolean = try {
        session.outgoing.send(Frame.Text(text))
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    override suspend fun close() {
        try {
            session.close(CloseReason(CloseReason.Codes.NORMAL, ""))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Already gone: closing is moot.
        }
    }
}

private val STATUS_PATTERNS = listOf(
    Regex("""but was\D{0,3}(\d{3})"""),
    Regex("""status(?: code)?\D{0,3}(\d{3})""", RegexOption.IGNORE_CASE),
)

/** The HTTP status of a refused upgrade, from a [ResponseException] or the engine's message. */
internal fun handshakeStatus(error: Throwable): Int? {
    var current: Throwable? = error
    var depth = 0
    while (current != null && depth < 5) {
        if (current is ResponseException) return current.response.status.value
        val message = current.message.orEmpty()
        for (pattern in STATUS_PATTERNS) {
            val status = pattern.find(message)?.groupValues?.get(1)?.toIntOrNull()
            if (status != null && status in 300..599 && status != 101) return status
        }
        current = current.cause
        depth++
    }
    return null
}

package stapel.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Protocol
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.wire.ApiTransport
import stapel.wire.AuthRequirement
import stapel.wire.OperationCall
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** A kept HTTP/2 connection that went silent: no GOAWAY, no FIN, as when a mobile NAT forgets it. */
class KeptHttp2Test {
    private enum class Silence { NothingArrives, AnswerLost }

    /** HTTP/2 without TLS, as much of it as one small request and its answer need. */
    private class Server : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val connections = AtomicInteger()

        /** One entry per request read whole: the number of its connection. */
        val reached = CopyOnWriteArrayList<Int>()

        /** How the connections open at the moment it is set behave from then on. */
        @Volatile private var silent: Pair<Silence, Int>? = null
        val base get() = "http://127.0.0.1:${socket.localPort}"

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val client = try { socket.accept() } catch (_: IOException) { break }
                    val number = connections.incrementAndGet()
                    thread(isDaemon = true) {
                        try { client.use { serve(it, number) } } catch (_: EOFException) { /* The client hung up. */ } catch (_: IOException) { /* The same. */ }
                    }
                }
            }
        }

        fun goSilent(how: Silence) {
            silent = how to connections.get()
        }

        private fun silence(number: Int) = silent?.takeIf { number <= it.second }?.first

        private fun serve(client: Socket, number: Int) {
            client.tcpNoDelay = true
            val input = DataInputStream(client.getInputStream())
            input.readFully(ByteArray(PREFACE))
            val output = client.getOutputStream()
            fun frame(type: Int, flags: Int, stream: Int, body: ByteArray = ByteArray(0)) {
                output.write(byteArrayOf(0, 0, body.size.toByte(), type.toByte(), flags.toByte(), (stream shr 24).toByte(), (stream shr 16).toByte(), (stream shr 8).toByte(), stream.toByte()) + body)
                output.flush()
            }
            frame(SETTINGS, 0, 0)
            while (true) {
                val length = input.readUnsignedShort() shl 8 or input.readUnsignedByte()
                val type = input.readUnsignedByte()
                val flags = input.readUnsignedByte()
                val stream = input.readInt()
                input.readFully(ByteArray(length))
                val silence = silence(number)
                if (silence == Silence.NothingArrives) continue
                if (type == SETTINGS && flags and ACK == 0) frame(SETTINGS, ACK, 0)
                if ((type == HEADERS || type == DATA) && flags and END_STREAM != 0) {
                    reached += number
                    if (silence != null) continue
                    frame(HEADERS, END_HEADERS, stream, byteArrayOf(STATUS_200))
                    frame(DATA, END_STREAM, stream, """{"id":"u1"}""".toByteArray())
                }
            }
        }

        override fun close() = socket.close()

        private companion object {
            const val PREFACE = 24
            const val DATA = 0
            const val HEADERS = 1
            const val SETTINGS = 4
            const val ACK = 1
            const val END_STREAM = 1
            const val END_HEADERS = 4

            /** `:status: 200` in the static table of HPACK. */
            const val STATUS_200 = 0x88.toByte()
        }
    }

    private val write = spec<Unit, Me>(id = "message_send", method = "POST", auth = AuthRequirement.None, success = mapOf(200 to Me.serializer()))

    private fun api(server: Server, wire: HttpTransport) = StapelTransport(
        deps(testEnvironment("${server.base}/")),
        NetworkConfig(timeouts = TimeoutPolicy(socket = 1.seconds, request = 5.seconds)),
        transport = wire,
    )

    private fun test(block: suspend CoroutineScope.(Server, ApiTransport) -> Unit) = runBlocking(Dispatchers.IO) {
        Server().use { server ->
            okHttpTransport(CertificatePins.None, connections = ConnectionPolicy(1.minutes, 1.milliseconds)) {
                protocols(listOf(Protocol.H2_PRIOR_KNOWLEDGE))
            }.use { block(server, api(server, it)) }
        }
    }

    @Test
    fun aWriteKeepsTheConnectionWhateverItsPause() = test { server, api ->
        repeat(3) {
            assertIs<StapelResult.Ok<*>>(api.execute(write, OperationCall()))
            delay(50.milliseconds)
        }
        assertEquals(1, server.connections.get())
        assertEquals(3, server.reached.size)
    }

    @Test
    fun aWriteOnASilentConnectionIsAnErrorAndNeverADouble() {
        for (silence in Silence.entries) test { server, api ->
            assertIs<StapelResult.Ok<*>>(api.execute(write, OperationCall()))
            server.goSilent(silence)
            server.reached.clear()
            val failed = assertIs<StapelResult.Err<TestError>>(api.execute(write, OperationCall()), "$silence")
            assertIs<TransportFailure.NoResponse>((failed.error as TestError.Transport).failure, "$silence")
            delay(300.milliseconds)
            assertEquals(if (silence == Silence.AnswerLost) 1 else 0, server.reached.size, "$silence: arrivals")
            // Asked for again by the person, it goes out on a new connection.
            assertIs<StapelResult.Ok<*>>(api.execute(write, OperationCall()), "$silence")
            assertEquals(2, server.reached.last(), "$silence: connection")
        }
    }
}

package stapel.listings.seller

import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.session.SessionState
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.wire.ApiTransport
import stapel.wire.CallAccount
import stapel.wire.OperationCall
import stapel.wire.OperationSpec

internal val DAY: Instant = Instant.parse("2026-03-04T05:06:07Z")

internal fun refusal(code: String, status: Int): FakeAnswer =
    FakeAnswer.Refusal(ErrorEnvelope(ErrorCode(code), status, ErrorParams(emptyMap()), serverText = code))

internal fun member(generation: Long, account: String = "u$generation"): SessionState = SessionState.Authenticated(generation, account)

/** The listing [call] is about. */
internal fun idOf(call: OperationCall<*>): Int = call.pathParams.first().toInt()

/** A transport whose answers can be held back; the answer is decided when the request is sent. */
internal class GatedTransport(private val fake: FakeApiTransport) : ApiTransport by fake {
    private val gates = mutableListOf<Pair<String, CompletableDeferred<Unit>>>()
    private val loose = HashSet<CompletableDeferred<Unit>>()
    private val before = HashSet<CompletableDeferred<Unit>>()

    /** The account each call was made for, by operation id: [NAMELESS] for a session that names none, null for a call bound to nobody. */
    val madeFor = mutableListOf<Pair<String, String?>>()

    /** Like [holdNext], but a caller that gives up is let go, as a client that drops a request the server still works on. */
    fun holdNextLoosely(operationId: String): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { loose += it; gates += operationId to it }

    /** Holds the next answer to [operationId] until the result is completed. */
    fun holdNext(operationId: String): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { gates += operationId to it }

    /** Holds the next request of [operationId] on its way: the server sees it once the result is completed. */
    fun delayNext(operationId: String): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { before += it; gates += operationId to it }

    override suspend fun <B, T, E : StapelError> execute(spec: OperationSpec<B, T, E>, call: OperationCall<B>): StapelResult<T, E> {
        val gate = gates.firstOrNull { it.first == spec.id }?.also { gates -= it }?.second
        if (gate in before) withContext(NonCancellable) { gate?.await() }
        madeFor += spec.id to currentCoroutineContext()[CallAccount]?.let { it.id ?: NAMELESS }
        val answer = fake.execute(spec, call)
        gate?.let { if (it in loose) it.await() else withContext(NonCancellable) { it.await() } }
        return answer
    }

    companion object {
        const val NAMELESS = "(nameless)"
    }
}

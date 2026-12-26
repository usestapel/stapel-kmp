package stapel.push

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import stapel.result.InternalStapelApi
import stapel.runtime.DeviceOnlyStore
import stapel.runtime.moveToDeviceOnly
import kotlin.coroutines.CoroutineContext

/** The platform preferences earlier builds kept the push state in; a device backup carries those. */
internal interface EarlierPushStore {
    /** The record, or null when there is none of its keys. */
    fun record(): PushRecord?

    fun removeRecord()

    /** The offers' answers as [encodeOffers] wrote them, or null. */
    fun offers(): String?

    fun removeOffers()
}

/** The directory of the platform's push stores. */
internal const val PUSH_DIRECTORY = "stapel-push"

/** Taking over what an earlier build kept is one step for every store of the process: a save never lands inside it. */
private val takeOver = Mutex()

/**
 * The [PushStore] on a [DeviceOnlyStore]: the whole record as one text, so a write replaces it or leaves the previous one.
 *
 * A record of an earlier build is taken over on the first read, with every choice in it. Its registration fingerprint is
 * not: it may have been restored from another device's backup, and it would claim a token this device never had.
 * The registered account stays, for what an earlier opt-out and a sign-out cut short need it for.
 */
@OptIn(InternalStapelApi::class)
internal class DeviceOnlyPushStore(
    private val files: DeviceOnlyStore,
    private val earlier: EarlierPushStore,
    private val io: CoroutineContext,
) : PushStore {
    override suspend fun load(): PushRecord = takeOver.withLock {
        withContext(io) {
            val old = { earlier.record()?.let { encodeRecordText(it.copy(registeredFingerprint = null)) } }
            decodeRecordText(moveToDeviceOnly(files, RECORD, old, earlier::removeRecord))
        }
    }

    override suspend fun save(record: PushRecord): Unit = takeOver.withLock { files.write(RECORD, encodeRecordText(record)) }

    private companion object {
        const val RECORD = "record"
    }
}

/** The [PushOfferStore] beside it. An answer that cannot be written holds for the process. */
@OptIn(InternalStapelApi::class)
internal class DeviceOnlyPushOfferStore(
    private val files: DeviceOnlyStore,
    private val earlier: EarlierPushStore,
    private val io: CoroutineContext,
) : PushOfferStore {
    private var unsaved: Map<String, Long>? = null

    override suspend fun load(): Map<String, Long> = takeOver.withLock {
        unsaved ?: withContext(io) { decodeOffers(moveToDeviceOnly(files, OFFERS, earlier::offers, earlier::removeOffers)) }
    }

    override suspend fun save(answers: Map<String, Long>): Unit = takeOver.withLock {
        unsaved = try {
            files.write(OFFERS, encodeOffers(answers))
            null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            answers
        }
    }

    private companion object {
        const val OFFERS = "offers"
    }
}

private const val RECORD_FORMAT = "stapel.push 1"

/** [record] as text: the format line, then `<field>` TAB `<value>` per line, a set as one line per account. */
internal fun encodeRecordText(record: PushRecord): String = buildString {
    fun line(field: String, value: String?) {
        if (value != null) append(field).append('\t').append(value.replace("%", "%25").replace("\n", "%0A")).append('\n')
    }
    append(RECORD_FORMAT).append('\n')
    line("enabled", record.enabled.toString())
    record.optedOut.sorted().forEach { line("optedOut", it) }
    record.offered.sorted().forEach { line("offered", it) }
    line("fingerprint", record.registeredFingerprint)
    line("account", record.registeredAccount)
    line("sessionAccount", record.sessionAccount)
    line("installationOptedOut", record.installationOptedOut.toString())
    line("refusedTimeZone", record.refusedTimeZone?.encode())
    line("refusedLocale", record.refusedLocale?.encode())
}

/** The record [text] holds; none, or another format, is the default record (push off). */
internal fun decodeRecordText(text: String?): PushRecord {
    val lines = text.orEmpty().split('\n')
    if (lines.first() != RECORD_FORMAT) return PushRecord()
    val fields = lines.drop(1).filter { '\t' in it }
        .groupBy({ it.substringBefore('\t') }, { it.substringAfter('\t').replace("%0A", "\n").replace("%25", "%") })
    fun one(field: String): String? = fields[field]?.lastOrNull()
    return PushRecord(
        enabled = one("enabled") == "true",
        optedOut = fields["optedOut"].orEmpty().toSet(),
        offered = fields["offered"].orEmpty().toSet(),
        registeredFingerprint = one("fingerprint"),
        registeredAccount = one("account"),
        installationOptedOut = one("installationOptedOut") == "true",
        refusedTimeZone = decodeRefusedValue(one("refusedTimeZone")),
        refusedLocale = decodeRefusedValue(one("refusedLocale")),
        sessionAccount = one("sessionAccount"),
    )
}

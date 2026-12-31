package stapel.push

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import stapel.result.InternalStapelApi
import stapel.runtime.DeviceOnlyStore
import stapel.runtime.moveToDeviceOnly
import kotlin.coroutines.CoroutineContext

/** The platform preferences, which a device backup carries: earlier builds kept the push state there, now only [turnedOff]. */
internal interface PushPreferences {
    /** The last choice on a device of this app was push off or refused. Names nobody, so it may travel. */
    var turnedOff: Boolean

    /** The record of an earlier build, or null when there is none of its keys. */
    fun record(): PushRecord?

    fun removeRecord()

    /** The offers' answers as [encodeOffers] wrote them, or null. */
    fun offers(): String?

    fun removeOffers()
}

/** Moves the record an earlier build kept; the opt-out in it goes on travelling as [PushPreferences.turnedOff]. */
@OptIn(InternalStapelApi::class)
private suspend fun moveRecord(files: DeviceOnlyStore, preferences: PushPreferences): String? {
    val old = preferences.record()
    return moveToDeviceOnly(
        files,
        RECORD,
        old = { old?.let { encodeRecordText(it.copy(registeredFingerprint = null)) } },
        removeOld = {
            if (old != null && (old.installationOptedOut || old.optedOut.isNotEmpty())) preferences.turnedOff = true
            preferences.removeRecord()
        },
    )
}

@OptIn(InternalStapelApi::class)
private suspend fun moveOffers(files: DeviceOnlyStore, preferences: PushPreferences): String? =
    moveToDeviceOnly(files, OFFERS, preferences::offers, preferences::removeOffers)

/** The other store's part of a move: what fails there is that store's to report, when it is read. */
private suspend fun alongside(move: suspend () -> Unit) {
    try {
        move()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Left where it is for the next load.
    }
}

private const val RECORD = "record"
private const val OFFERS = "offers"

/** The directory of the platform's push stores. */
internal const val PUSH_DIRECTORY = "stapel-push"

/** Taking over what an earlier build kept is one step for every store of the process: a save never lands inside it. */
private val takeOver = Mutex()

/**
 * The [PushStore] on a [DeviceOnlyStore]: the whole record as one text, so a write replaces it or leaves the previous one.
 *
 * A record of an earlier build is taken over on the first read, with every choice in it. Its registration fingerprint is
 * not: it may have been restored from another device's backup, and it would claim a token this device never had.
 * The registered account stays, for what an earlier opt-out and a sign-out cut short need it for. The offers' answers of
 * that build move with it, so an app without the offers leaves no account names in the preferences either.
 *
 * With no record and [PushPreferences.turnedOff] set (a new device after a restore), push is off for the installation
 * until the person turns it on.
 */
internal class DeviceOnlyPushStore(
    private val files: DeviceOnlyStore,
    private val preferences: PushPreferences,
    private val io: CoroutineContext,
) : PushStore {
    override suspend fun load(): PushRecord = takeOver.withLock {
        withContext(io) {
            if (preferences.offers() != null) alongside { moveOffers(files, preferences) }
            when (val text = moveRecord(files, preferences)) {
                null -> PushRecord(installationOptedOut = preferences.turnedOff)
                else -> decodeRecordText(text)
            }
        }
    }

    override suspend fun save(record: PushRecord): Unit = takeOver.withLock { files.write(RECORD, encodeRecordText(record)) }

    override suspend fun rememberTurnedOff(off: Boolean): Unit = withContext(io) { preferences.turnedOff = off }
}

/** The [PushOfferStore] beside it; its first load moves the record too. An answer that cannot be written holds for the process. */
internal class DeviceOnlyPushOfferStore(
    private val files: DeviceOnlyStore,
    private val preferences: PushPreferences,
    private val io: CoroutineContext,
) : PushOfferStore {
    private var unsaved: Map<String, Long>? = null

    override suspend fun load(): Map<String, Long> = takeOver.withLock {
        unsaved ?: withContext(io) {
            alongside { if (preferences.record() != null) moveRecord(files, preferences) }
            decodeOffers(moveOffers(files, preferences))
        }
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
    line("tokenDeletionOwed", record.tokenDeletionOwed.toString())
}

/** The record [text] holds. Another format (a newer build's) throws: what cannot be read is not an absent record. */
internal fun decodeRecordText(text: String): PushRecord {
    val lines = text.split('\n')
    check(lines.first() == RECORD_FORMAT) { "the push record is in a format this build does not know" }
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
        tokenDeletionOwed = one("tokenDeletionOwed") == "true",
    )
}

package stapel.push.testing

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.receiveAsFlow
import stapel.push.DevicePlatform
import stapel.push.DeviceStatus
import stapel.push.ForegroundPresentation
import stapel.push.ProviderAvailability
import stapel.push.PushChannelSpec
import stapel.push.PushDevice
import stapel.push.PushDeviceRegistry
import stapel.push.PushError
import stapel.push.PushEvent
import stapel.push.PushMessage
import stapel.push.PushPermission
import stapel.push.PushProvider
import stapel.push.PushToken
import stapel.push.RegistryError
import stapel.push.ReportField
import stapel.push.TokenKind
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ServerRefusal
import stapel.result.StapelResult

/** Taken for one append: the controller asks for the permission beside its other calls, and fakes share a journal. */
private val recording = MutableStateFlow(false)

private fun MutableList<String>.record(call: String) {
    while (!recording.compareAndSet(expect = false, update = true)) {
        // Another thread appends: a list append long.
    }
    try {
        add(call)
    } finally {
        recording.value = false
    }
}

/**
 * A scriptable [PushProvider]: tokens are `fake-token-<n>` (see `tokenPrefix`), the OS answers [osAnswer] to a prompt,
 * and every call is appended to [log] (`permission`, `request:<provisional>`, `token`, `delete`,
 * `channels:<ids>`, `foreground:<mode>`). Passes [PushProviderContract].
 *
 * @param availability what the provider reports; anything but Ready answers every call without throwing.
 * @param platform the platform its tokens are registered for.
 * @param journal where calls are appended; share one list with [FakeDeviceRegistry] to assert the order across both.
 * @param tokenPrefix tokens are `<prefix>-<n>`; give each run its own against a real registry (tokens are unique there).
 */
public class FakePushProvider(
    /** What the provider reports. */
    override val availability: ProviderAvailability = ProviderAvailability.Ready,
    /** The platform its tokens are registered for. */
    override val platform: DevicePlatform? = DevicePlatform.Android,
    /** The provider id. */
    override val id: String = "fake",
    /** Whether the registry takes its tokens. */
    override val transactional: Boolean = true,
    journal: MutableList<String> = mutableListOf(),
    private val tokenPrefix: String = "fake-token",
) : PushProvider {
    /** Every call, in order. */
    public val log: MutableList<String> = journal

    /** The current OS permission. */
    public var osPermission: PushPermission = PushPermission.NotDetermined

    /** What the OS prompt answers ([PushPermission.Provisional] is answered to a provisional request automatically). */
    public var osAnswer: PushPermission = PushPermission.Granted

    /** When set, [token] fails with this error. */
    public var tokenFailure: PushError? = null

    /** While true the OS does not answer: [knownPermission] and [requestKnownPermission] are null, nobody is asked. */
    public var silent: Boolean = false

    /** How many OS prompts were shown. */
    public var prompts: Int = 0
        private set

    private var serial = 0
    private var current: PushToken? = null

    /** The last foreground presentation set. */
    public var foreground: ForegroundPresentation? = null
        private set

    /** The channels last ensured. */
    public var channels: List<PushChannelSpec> = emptyList()
        private set

    private val rotations = MutableSharedFlow<PushToken>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val incoming = Channel<PushEvent>(Channel.UNLIMITED)

    /** See [stapel.push.PushProvider] / [stapel.push.PushDeviceRegistry]; recorded in [log]. */
    override val tokens: Flow<PushToken> = rotations.asSharedFlow()
    /** See [stapel.push.PushProvider] / [stapel.push.PushDeviceRegistry]; recorded in [log]. */
    override val events: Flow<PushEvent> = incoming.receiveAsFlow()

    private val ready get() = availability == ProviderAvailability.Ready

    /** See [stapel.push.PushProvider] / [stapel.push.PushDeviceRegistry]; recorded in [log]. */
    override suspend fun permission(): PushPermission {
        log.record("permission")
        return if (ready) osPermission else PushPermission.Unsupported
    }

    /** [permission], or null while [silent]. */
    override suspend fun knownPermission(): PushPermission? = permission().takeUnless { ready && silent }

    private val lateAnswers = MutableSharedFlow<PushPermission>(extraBufferCapacity = 16)

    /** What [answerLate] sent. */
    override val permissionAnswers: Flow<PushPermission> = lateAnswers.asSharedFlow()

    /** The OS answers a permission query it had been silent on: [osPermission]. */
    public fun answerLate() {
        silent = false
        lateAnswers.tryEmit(osPermission)
    }

    /** See [stapel.push.PushProvider] / [stapel.push.PushDeviceRegistry]; recorded in [log]. */
    override suspend fun requestPermission(provisional: Boolean): PushPermission {
        log.record("request:$provisional")
        if (!ready) return PushPermission.Unsupported
        if (osPermission == PushPermission.NotDetermined) {
            if (provisional && platform == DevicePlatform.Ios) {
                osPermission = PushPermission.Provisional
            } else {
                prompts++
                osPermission = osAnswer
            }
        }
        return osPermission
    }

    /** [requestPermission], or null while [silent]; recorded in [log] either way. */
    override suspend fun requestKnownPermission(provisional: Boolean): PushPermission? {
        if (!ready || !silent) return requestPermission(provisional)
        log.record("request:$provisional")
        return null
    }

    /** See [stapel.push.PushProvider] / [stapel.push.PushDeviceRegistry]; recorded in [log]. */
    override suspend fun token(): StapelResult<PushToken, PushError> {
        log.record("token")
        if (!ready) return StapelResult.Err(PushError.Unavailable(availability))
        tokenFailure?.let { return StapelResult.Err(it) }
        val token = current ?: mint()
        return StapelResult.Ok(token)
    }

    /** See [stapel.push.PushProvider] / [stapel.push.PushDeviceRegistry]; recorded in [log]. */
    override suspend fun deleteToken(): StapelResult<Unit, PushError> {
        log.record("delete")
        if (!ready) return StapelResult.Err(PushError.Unavailable(availability))
        current = null
        return StapelResult.Ok(Unit)
    }

    /** See [stapel.push.PushProvider] / [stapel.push.PushDeviceRegistry]; recorded in [log]. */
    override fun setForegroundPresentation(presentation: ForegroundPresentation) {
        log.record("foreground:${presentation.name}")
        foreground = presentation
    }

    /** See [stapel.push.PushProvider] / [stapel.push.PushDeviceRegistry]; recorded in [log]. */
    override fun ensureChannels(channels: List<PushChannelSpec>) {
        log.record("channels:${channels.joinToString(",") { it.id }}")
        this.channels = channels
    }

    /** The token currently held, without minting. */
    public val currentToken: PushToken? get() = current

    /** The provider rotates its token on its own (as FCM does) and reports it. */
    public fun rotate(): PushToken = mint().also { rotations.tryEmit(it) }

    /** A notification arrives. */
    public fun receive(message: PushMessage, foreground: Boolean) {
        incoming.trySend(PushEvent.Received(message, foreground))
    }

    /** The person taps a notification (also the launch notification); [here]: the app already shows its link. */
    public fun open(message: PushMessage, actionId: String? = null, here: Boolean = false) {
        incoming.trySend(PushEvent.Opened(message, actionId, here))
    }

    private fun mint(): PushToken = PushToken("$tokenPrefix-${++serial}", TokenKind.Fcm, id).also { current = it }
}

/** A message for tests with the given `data`; the type defaults to `test_message`. */
public fun pushMessage(
    data: Map<String, String> = emptyMap(),
    title: String? = "Title",
    body: String? = "Body",
    provider: String = "fake",
): PushMessage = PushMessage(
    id = "m-${data.hashCode()}",
    title = title,
    body = body,
    data = mapOf("notification_type" to "test_message") + data,
    provider = provider,
)

/**
 * An in-memory device registry with the backend's rules: one row per installation and account, a
 * token live for another account on another installation is refused (409), guests are refused
 * (403), a report without a token records the installation's denied permission (on the row of that
 * installation, or a tokenless row), a time zone in [refusedTimeZones] or a locale in [refusedLocales] is
 * refused as an invalid field (400). Every call is appended to [log]
 * (`register:<fingerprint>` or `register:-denied` without a token, `unregister:<installation>`,
 * `status:<fingerprint>`); every report body to [reports].
 */
public class FakeDeviceRegistry(
    /** Who the bearer is right now; null = a guest or no session. */
    public var account: () -> String?,
    journal: MutableList<String> = mutableListOf(),
    /** Answers as a registry without the device report does: a report without a token is refused (400, settled). */
    public var legacy: Boolean = false,
) : PushDeviceRegistry {
    /**
     * One registered row.
     *
     * @property account the owning account.
     * @property installationId the installation.
     * @property fingerprint the token's fingerprint; null on a tokenless row.
     * @property active false once the provider rejected it.
     * @property permission the permission the installation last reported.
     */
    public data class Row(
        val account: String,
        val installationId: String,
        val fingerprint: String?,
        val active: Boolean = true,
        val permission: PushPermission? = null,
    )

    /** The rows. */
    public val rows: MutableList<Row> = mutableListOf()

    /** Every call, in order. */
    public val log: MutableList<String> = journal

    /** Every report received, in order (refused ones too). */
    public val reports: MutableList<PushDevice> = mutableListOf()

    /** When set, every call fails with this refusal. */
    public var failure: StapelResult.Err<RegistryError>? = null

    /** Refusals answered by the next calls of [register], one each, before [failure] and the rules. */
    public val nextRegisterFailures: ArrayDeque<StapelResult.Err<RegistryError>> = ArrayDeque()

    /** When set, [register] suspends here before answering (a report in flight). */
    public var gate: (suspend () -> Unit)? = null

    /** Time zones [register] refuses (`error.400.invalid_timezone`). */
    public val refusedTimeZones: MutableSet<String> = mutableSetOf()

    /** Locales [register] refuses (`error.400.invalid_locale`). */
    public val refusedLocales: MutableSet<String> = mutableSetOf()

    /** See [stapel.push.PushProvider] / [stapel.push.PushDeviceRegistry]; recorded in [log]. */
    override suspend fun register(device: PushDevice): StapelResult<Unit, RegistryError> {
        val token = device.token
        log.record("register:${token?.fingerprint ?: "-denied"}")
        reports += device
        gate?.invoke()
        nextRegisterFailures.removeFirstOrNull()?.let { return it }
        failure?.let { return it }
        val who = account() ?: return StapelResult.Err(RegistryError.NotAllowed(refusal(403, "error.403.forbidden")))
        if (device.timeZone != null && device.timeZone in refusedTimeZones) {
            return StapelResult.Err(RegistryError.InvalidField(ReportField.TimeZone, refusal(400, "error.400.invalid_timezone")))
        }
        if (device.locale != null && device.locale in refusedLocales) {
            return StapelResult.Err(RegistryError.InvalidField(ReportField.Locale, refusal(400, "error.400.invalid_locale")))
        }
        if (token == null) {
            if (legacy) return StapelResult.Err(RegistryError.Rejected(refusal(400, "error.400.field.required")))
            val mine = rows.indexOfFirst { it.installationId == device.installationId && it.account == who }
            if (mine >= 0) {
                rows[mine] = rows[mine].copy(permission = device.permission)
            } else {
                rows.removeAll { it.installationId == device.installationId && it.fingerprint == null }
                rows += Row(who, device.installationId, null, active = false, permission = device.permission)
            }
            return StapelResult.Ok(Unit)
        }
        val fp = token.fingerprint
        if (rows.any { it.fingerprint == fp && it.account != who && it.installationId != device.installationId }) {
            return StapelResult.Err(RegistryError.HeldByAnotherAccount(refusal(409, "error.409.conflict")))
        }
        // Account switch: the installation's rows under other accounts go; one row per installation and account.
        rows.removeAll { it.installationId == device.installationId || it.fingerprint == fp }
        rows += Row(who, device.installationId, fp, permission = device.permission)
        return StapelResult.Ok(Unit)
    }

    /** See [stapel.push.PushProvider] / [stapel.push.PushDeviceRegistry]; recorded in [log]. */
    override suspend fun unregister(installationId: String): StapelResult<Unit, RegistryError> {
        log.record("unregister:$installationId")
        failure?.let { return it }
        val who = account() ?: return StapelResult.Err(RegistryError.NotAllowed(refusal(403, "error.403.forbidden")))
        rows.removeAll { it.installationId == installationId && it.account == who }
        return StapelResult.Ok(Unit)
    }

    /** See [stapel.push.PushProvider] / [stapel.push.PushDeviceRegistry]; recorded in [log]. */
    override suspend fun status(token: PushToken): StapelResult<DeviceStatus, RegistryError> {
        log.record("status:${token.fingerprint}")
        failure?.let { return it }
        val who = account() ?: return StapelResult.Err(RegistryError.NotAllowed(refusal(403, "error.403.forbidden")))
        val row = rows.firstOrNull { it.fingerprint == token.fingerprint && it.account == who }
        return StapelResult.Ok(
            when {
                row == null -> DeviceStatus.Absent
                row.active -> DeviceStatus.Registered
                else -> DeviceStatus.Inactive
            },
        )
    }

    /** The provider rejected [token] on a send (the backend marks the row inactive). */
    public fun deactivate(token: PushToken) {
        for (i in rows.indices) if (rows[i].fingerprint == token.fingerprint) rows[i] = rows[i].copy(active = false)
    }

    /** A transport-level failure ([RegistryError.Failed]) for scripting [failure] and [nextRegisterFailures]. */
    public fun transportFailure(): StapelResult.Err<RegistryError> = StapelResult.Err(RegistryError.Failed(refusal(503, "error.503.unavailable")))

    /** A refusal that retrying the same report will not fix ([RegistryError.Failed] with a 4xx) for scripting. */
    public fun clientFailure(status: Int = 400, code: String = "error.400.invalid_device_id"): StapelResult.Err<RegistryError> =
        StapelResult.Err(RegistryError.Failed(refusal(status, code)))

    /** A settled refusal ([RegistryError.Rejected]: a server without the device registry, 404) for scripting. */
    public fun noRegistry(): StapelResult.Err<RegistryError> = StapelResult.Err(RegistryError.Rejected(refusal(404, "error.404.not_found")))

    private fun refusal(status: Int, code: String) = ServerRefusal(ErrorEnvelope(ErrorCode(code), status))
}

package stapel.chat.ui

import stapel.chat.api.model.ConversationResponseMembership
import stapel.chat.api.model.ConversationResponseKind
import androidx.compose.runtime.Composable
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import stapel.chat.api.model.AttachmentResponse
import stapel.chat.api.model.ConversationResponse
import stapel.chat.api.model.ParticipantResponse
import stapel.chat.model.isUnavailable
import stapel.image.PreviewKind
import stapel.image.StapelImage
import stapel.image.VariantMeta
import stapel.realtime.RealtimeDegradation
import stapel.realtime.RealtimeRefusal
import stapel.realtime.RealtimeState
import stapel.realtime.StreamState
import stapel.realtime.StreamStatus
import stapel.ui.stapelString
import kotlin.time.Instant

/** `HH:mm` of [instant] in [zone] (the bubble time). */
internal fun timeOfDay(instant: Instant, zone: TimeZone): String {
    val t = instant.toLocalDateTime(zone)
    return "${t.hour.toString().padStart(2, '0')}:${t.minute.toString().padStart(2, '0')}"
}

/** The calendar day of [instant] in [zone]. */
internal fun dayOf(instant: Instant, zone: TimeZone): LocalDate = instant.toLocalDateTime(zone).date

/** "Today", "Yesterday", or the date (with the year when it is not this year). */
@Composable
internal fun dayLabel(day: LocalDate, clock: ChatClock): String {
    val today = clock.now?.let { dayOf(it, clock.zone) }
    return when {
        today != null && day == today -> stapelString(ChatUiStrings.Today)
        today != null && day == today.minus(DatePeriod(days = 1)) -> stapelString(ChatUiStrings.Yesterday)
        else -> {
            val month = stapelString(ChatUiStrings.Months[day.month.ordinal])
            if (today != null && today.year == day.year) {
                stapelString(ChatUiStrings.DayMonth, "day" to day.day, "month" to month)
            } else {
                stapelString(ChatUiStrings.DayMonthYear, "day" to day.day, "month" to month, "year" to day.year)
            }
        }
    }
}

/** "at 12:30", "yesterday at 12:30" or a date: the `{when}` of "Last seen {when}". */
@Composable
internal fun momentLabel(instant: Instant, clock: ChatClock): String {
    val day = dayOf(instant, clock.zone)
    val today = clock.now?.let { dayOf(it, clock.zone) }
    val time = timeOfDay(instant, clock.zone)
    return when {
        today != null && day == today -> stapelString(ChatUiStrings.WhenToday, "time" to time)
        today != null && day == today.minus(DatePeriod(days = 1)) -> stapelString(ChatUiStrings.WhenYesterday, "time" to time)
        else -> dayLabel(day, clock)
    }
}

/** The participants other than [viewer] who have not left. */
internal fun ConversationResponse.others(viewer: String?): List<ParticipantResponse> =
    participants.orEmpty().filter { it.userId != viewer && it.leftAt == null }

/**
 * The row / header title: the room's topic, else the other people's names, else "Name unavailable"; a neutral
 * word while the conversation itself is not known.
 */
@Composable
internal fun conversationTitle(conversation: ConversationResponse?, viewer: String?): String {
    if (conversation == null) return stapelString(ChatUiStrings.ThreadUnknownTitle)
    conversation.title?.takeIf { it.isNotBlank() }?.let { return it }
    val people = LocalChatPeople.current
    val unnamed = stapelString(ChatStrings.PersonUnnamed)
    val names = conversation.others(viewer).map { people.person(it.userId)?.name ?: unnamed }
    return if (names.isEmpty()) unnamed else names.joinToString(", ")
}

/**
 * The one person the viewer is talking to, or null: the other participant of a direct conversation, or of a
 * support conversation of two (who answers). A group, a kind unknown here and a room its scope gives access
 * to (`membership=scope`) have none, however many are in them.
 */
internal fun ConversationResponse.counterpart(viewer: String?): ParticipantResponse? =
    others(viewer).singleOrNull()?.takeIf {
        membership != ConversationResponseMembership.Scope &&
            (kind == ConversationResponseKind.Direct || (kind == ConversationResponseKind.Support && participants.orEmpty().size == 2))
    }

/** The presence line of the [counterpart]: online, last seen, offline; null where there is none. */
@Composable
internal fun presenceLine(conversation: ConversationResponse?, viewer: String?, clock: ChatClock): String? {
    val peer = conversation?.counterpart(viewer) ?: return null
    val until = peer.onlineUntil
    val stillOnline = peer.online == true && (until == null || clock.now == null || until > clock.now)
    return when {
        stillOnline -> stapelString(ChatStrings.PresenceOnline)
        peer.lastSeenAt != null -> stapelString(ChatStrings.PresenceLastSeen, "when" to momentLabel(peer.lastSeenAt!!, clock))
        else -> stapelString(ChatStrings.PresenceUnknown)
    }
}

/**
 * The short transport word for the header while the thread's stream is not live ("Connecting…",
 * "Catching up…", "Reconnecting…"); null when live, idle, or when the degradation line speaks instead.
 */
@Composable
internal fun transportWord(stream: StreamStatus?, realtime: RealtimeState): String? {
    if (degradationKey(stream, realtime) != null) return null
    return when (stream?.state) {
        StreamState.Connecting -> stapelString(ChatStrings.TransportConnecting)
        StreamState.Replaying, StreamState.Resync -> stapelString(ChatStrings.TransportCatchingUp)
        StreamState.Reconnecting -> stapelString(if (realtime.refreshing) ChatStrings.TransportRenewingCredential else ChatStrings.TransportReconnecting)
        else -> null
    }
}

/**
 * The sentence for a named silence: a refused stream (its refusal), or the aggregate's degradation
 * (never connected, reconnecting for long). Null while nothing is wrong. Never says "refreshing":
 * the chat has no polling fallback.
 */
internal fun degradationKey(stream: StreamStatus?, realtime: RealtimeState): stapel.i18n.StringKey? {
    val refusal = stream?.refusal?.takeIf { stream.state == StreamState.Refused }
        ?: realtime.refusal?.takeIf { realtime.degradation?.kind == RealtimeDegradation.Kind.Refused }
    if (refusal != null) {
        return when (refusal) {
            RealtimeRefusal.Session, RealtimeRefusal.HandshakeRefused -> ChatStrings.TransportSignInRequired
            RealtimeRefusal.Forbidden, RealtimeRefusal.StreamUnknown, RealtimeRefusal.ForeignOrigin, RealtimeRefusal.Protocol -> ChatStrings.TransportForbidden
            RealtimeRefusal.Revoked -> ChatStrings.TransportRevoked
        }
    }
    if (stream?.state == StreamState.Live) return null
    return when (realtime.degradation?.kind) {
        RealtimeDegradation.Kind.NeverConnected -> ChatUiStrings.TransportNeverConnected
        RealtimeDegradation.Kind.ReconnectingLong -> ChatStrings.TransportReconnectingLong
        RealtimeDegradation.Kind.Refused, null -> null
    }
}

/** The picture kinds this library renders inline. */
internal val PICTURE_TYPES: Set<String> = setOf("image", "gif")

/** Whether there is anything to load for this picture: its link or a size of it. Without either no request is made. */
internal val AttachmentResponse.loadable: Boolean
    get() = !isUnavailable && (!href.isNullOrBlank() || variants.orEmpty().any { it.toVariant() != null })

private val AttachmentJson = Json { ignoreUnknownKeys = true; isLenient = true }

/** This attachment as the image descriptor `StapelAsyncImage` takes (its ladder, inline preview, aspect). */
internal fun AttachmentResponse.toStapelImage(): StapelImage = StapelImage(
    source = "cdn",
    url = href ?: "",
    mime = mime,
    width = width,
    height = height,
    aspect = aspect,
    square = square == true,
    previewB64 = previewB64,
    variants = variants.orEmpty().mapNotNull { it.toVariant() },
    kind = type,
    previewKind = when (previewKind) {
        "blur" -> PreviewKind.Blur
        "poster" -> PreviewKind.Poster
        "waveform" -> PreviewKind.Waveform
        else -> null
    },
    durationMs = durationMs?.toLong(),
    posterUrl = posterUrl,
    metaStatus = metaStatus,
    metaReason = metaReason,
)

private fun JsonObject.toVariant(): VariantMeta? = try {
    AttachmentJson.decodeFromJsonElement(VariantMeta.serializer(), this)
} catch (e: kotlin.coroutines.cancellation.CancellationException) {
    throw e
} catch (_: kotlinx.serialization.SerializationException) {
    null
} catch (_: IllegalArgumentException) {
    null
}

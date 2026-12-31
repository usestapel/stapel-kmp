package stapel.recorder

import stapel.permissions.PermissionKind
import kotlin.jvm.JvmInline

/**
 * Where sound comes from. Open: an app or a later release adds kinds without changing this type.
 *
 * @property id the stable name (`microphone`).
 */
@JvmInline
public value class SourceKind(public val id: String) {
    /** The predefined kinds. */
    public companion object {
        /** The device's microphone. */
        public val Microphone: SourceKind = SourceKind("microphone")

        /** The other side of a phone or VoIP call. */
        public val Call: SourceKind = SourceKind("call")

        /** The sound of a browser tab. */
        public val BrowserTab: SourceKind = SourceKind("browser-tab")

        /** The sound of another application. */
        public val Application: SourceKind = SourceKind("application")
    }
}

/**
 * One source to record.
 *
 * @property kind what it is.
 * @property target which one, where the platform offers a choice (a device or application id); null = its default.
 */
public data class SourceRequest(val kind: SourceKind, val target: String? = null)

/** How several sources end up in files. */
public enum class TrackLayout {
    /** One file per source. */
    SeparateTracks,

    /** All sources in one file. */
    Mix,
}

/**
 * What to record.
 *
 * @property sources at least one.
 * @property layout separate files or one mix.
 * @property title the person's name for it, if any.
 */
public data class RecorderSpec(
    val sources: List<SourceRequest> = listOf(SourceRequest(SourceKind.Microphone)),
    val layout: TrackLayout = TrackLayout.SeparateTracks,
    val title: String? = null,
) {
    init {
        require(sources.isNotEmpty()) { "a recording needs at least one source" }
    }
}

/**
 * Whether a source can be recorded here. Open: a later release adds answers, so a `when` over it needs an `else`;
 * one that is not known may be tried, and [Recorder.start] answers.
 */
public interface SourceAvailability {
    /** Recording may start. */
    public data object Available : SourceAvailability

    /** The system has to be asked first, and will ask: `Permissions.request` of stapel-permissions before a start. */
    public data class NeedsPermission(
        /** For what. */
        val permission: PermissionKind,
    ) : SourceAvailability

    /** Refused, and the system will not ask again. */
    public data class PermissionRefused(
        /** What was refused. */
        val permission: PermissionKind,
        /** Whether the person can change it in the system settings; false when a policy of the device forbids it. */
        val settingsHelp: Boolean = true,
    ) : SourceAvailability

    /** The platform could do it; this build does not yet. */
    public data object NotBuiltYet : SourceAvailability

    /** The platform does not allow it. */
    public data class Impossible(
        /** Why, for a developer; not UI copy. */
        val reason: String,
    ) : SourceAvailability
}

/**
 * What a recorder can do on this platform.
 *
 * @property sources the answer per kind; a kind not listed is [SourceAvailability.NotBuiltYet].
 * @property combinations the sets of kinds that record at once.
 * @property layouts the track layouts that work.
 * @property background whether recording goes on when the app is not in front.
 */
public data class RecorderCapabilities(
    val sources: Map<SourceKind, SourceAvailability> = emptyMap(),
    val combinations: Set<Set<SourceKind>> = emptySet(),
    val layouts: Set<TrackLayout> = emptySet(),
    val background: Boolean = false,
) {
    /** The answer for [kind]. */
    public fun availability(kind: SourceKind): SourceAvailability = sources[kind] ?: SourceAvailability.NotBuiltYet
}

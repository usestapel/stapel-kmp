package stapel.recorder

import stapel.audio.AudioFileFormat
import stapel.audio.AudioHandle
import stapel.audio.AudioStorage
import kotlin.jvm.JvmInline
import kotlin.time.Duration
import kotlin.time.Instant

/** Who a recording can belong to: the app maps its session state onto this. */
public sealed interface RecorderAccount {
    /**
     * Not known: a session being restored, or on its way from one account to the next. Nothing is shown and nothing
     * counts as signed out; a recording that runs goes on unseen until it is known who came.
     */
    public data object Unknown : RecorderAccount

    /** Nobody is signed in, and nobody is about to be: what guests left behind is offered to whoever holds the device. */
    public data object SignedOut : RecorderAccount

    /** Somebody is. */
    public data class SignedIn(
        /** The account id. */
        val id: String,
        /** A guest session, which cannot be entered again once lost. */
        val guest: Boolean = false,
    ) : RecorderAccount
}

/**
 * A file, relative to a folder of the app: never an absolute path, which an app update may move.
 *
 * @property area the app folder's name, resolved by [RecorderFiles].
 * @property path the path under it.
 */
public data class FileRef(val area: String, val path: String) {
    init {
        require(area.isNotBlank() && path.isNotBlank()) { "a file reference needs an area and a path" }
        require(!path.startsWith("/") && ':' !in path && ".." !in path.split('/')) { "not a relative path: $path" }
    }
}

/**
 * Where [FileRef]s point now.
 *
 * @property storage reads and deletes the files.
 * @param root the current location of an area, asked at every use.
 */
public class RecorderFiles(public val storage: AudioStorage, private val root: (area: String) -> String) {
    /** The handle of [ref] as things are now. */
    public fun resolve(ref: FileRef): AudioHandle = AudioHandle(root(ref.area).trimEnd('/') + "/" + ref.path)
}

/**
 * What a file of a recording is for. Open: a recorder or a later release adds its own, so a `when` over it needs an
 * `else`; a file whose role is not known is left out of what is played or joined, and deleted with its recording.
 *
 * @property id the stable name (`segment`).
 */
@JvmInline
public value class FileRole(public val id: String) {
    /** The predefined roles. */
    public companion object {
        /** A piece of a source's sound, to be joined with the others in their order. */
        public val Segment: FileRole = FileRole("segment")

        /** The whole sound of a source (or of the mix), made from the segments: never joined with them. */
        public val Track: FileRole = FileRole("track")
    }
}

/**
 * A noted file of a session: a piece of one track, or the finished track itself.
 *
 * @property source whose sound.
 * @property file where it is.
 * @property format container and codec.
 * @property order its place in the track.
 * @property duration how long it is; null while it is being written, and for good when a crash cut it off.
 * @property role what it is for. A [FileRole.Track] without a [duration] was being written when the crash came: make it
 *   again from the segments.
 */
public data class RecordingSegment(
    val source: SourceKind,
    val file: FileRef,
    val format: AudioFileFormat,
    val order: Int,
    val duration: Duration?,
    val role: FileRole = FileRole.Segment,
)

/**
 * A finished file of a recording.
 *
 * @property source whose sound (the first source for a mix).
 * @property file where it is.
 * @property format container and codec.
 * @property duration how long it is.
 * @property bytes its size, when the recorder knows it; it may pass 2 GiB.
 */
public data class RecordedTrack(
    val source: SourceKind,
    val file: FileRef,
    val format: AudioFileFormat,
    val duration: Duration,
    val bytes: Long? = null,
)

/**
 * A recording waiting to be taken over.
 *
 * @property id stable across restarts; the upload's source key.
 * @property ownerAccountId whose it is: whoever stores it elsewhere keeps it that account's.
 * @property tracks its files.
 * @property duration how long it ran.
 * @property startedAt when.
 * @property title the person's name for it.
 * @property sources what was recorded.
 */
public data class FinishedRecording(
    val id: String,
    val ownerAccountId: String,
    val tracks: List<RecordedTrack>,
    val duration: Duration,
    val startedAt: Instant,
    val title: String?,
    val sources: List<SourceKind>,
)

/**
 * A session the journal holds and the outbox does not have yet: running, or cut off by a crash.
 *
 * @property id the session.
 * @property startedAt when it started.
 * @property title the person's name for it.
 * @property sources what it records.
 * @property layout tracks or a mix.
 * @property segments the noted files, the one that was being written included; [RecordingSegment.role] tells the pieces
 *   from the finished tracks.
 * @property running this process opened the session and did not end it: its recorder is at work, or gave up with
 *   [RecorderState.Failed] and left it here. False after a restart.
 */
public data class UnfinishedRecording(
    val id: String,
    val startedAt: Instant,
    val title: String?,
    val sources: List<SourceKind>,
    val layout: TrackLayout,
    val segments: List<RecordingSegment>,
    val running: Boolean = false,
)

/** A file of an orphaned recording, for "save file". */
public data class OrphanedFile(
    /** Where it is now. */
    val handle: AudioHandle,
    /** Container and codec. */
    val format: AudioFileFormat,
    /** What it is for: beside a finished [FileRole.Track] the segments hold the same sound again. */
    val role: FileRole,
    /** How long it is; null when it was cut off and may not play. */
    val duration: Duration?,
)

/**
 * A recording of a guest whose session is lost. No title and no owner: whoever holds the device sees it.
 *
 * @property startedAt when it started.
 * @property files its files, unfinished pieces included.
 */
public data class OrphanedRecording(val startedAt: Instant, val files: List<OrphanedFile>)

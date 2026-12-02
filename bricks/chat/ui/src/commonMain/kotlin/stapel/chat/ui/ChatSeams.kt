package stapel.chat.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.datetime.TimeZone
import stapel.chat.api.model.AttachmentResponse
import stapel.chat.model.ChatMessage
import stapel.image.StapelImage
import kotlin.time.Instant

/**
 * A person as the chat draws them.
 *
 * @property name the display name.
 * @property avatar their picture, or null (initials are drawn).
 */
@Immutable
public class ChatPerson(public val name: String, public val avatar: StapelImage? = null)

/**
 * Names the people of a conversation. The chat backend knows user ids only; the app answers from
 * whatever owns people (a profiles library, a directory). Composable, so an answer may load and
 * recompose. Null = not known: a row says "Name unavailable" (`chat.person.unnamed`), never an id.
 */
@Stable
public interface ChatPeople {
    /** The person [userId], or null while unknown. */
    @Composable
    public fun person(userId: String): ChatPerson?

    /** No directory: every name is unavailable. */
    public object None : ChatPeople {
        @Composable
        override fun person(userId: String): ChatPerson? = null
    }
}

/** The people seam of the subtree ([ChatPeople.None] unless a host provides one). */
public val LocalChatPeople: ProvidableCompositionLocal<ChatPeople> = staticCompositionLocalOf { ChatPeople.None }

/**
 * The moment and the time zone the chat formats against (times in bubbles, day chips, last seen).
 *
 * @property now the current moment; null = unknown, then day chips name dates, never "Today".
 * @property zone the person's time zone.
 */
@Immutable
public class ChatClock(public val now: Instant?, public val zone: TimeZone)

/** The clock of the subtree; the bindings provide the app's clock and time zone. */
public val LocalChatClock: ProvidableCompositionLocal<ChatClock> = staticCompositionLocalOf { ChatClock(null, TimeZone.UTC) }

/**
 * What the thread leaves to the app. Each null slot draws nothing; none of them is faked.
 *
 * @property composerLeading drawn at the start of the composer pill (an attach button).
 * @property composerIdle drawn in the send button's place while the composer is empty; when filled it
 *   replaces the built-in voice button ([LocalChatAudio]).
 * @property attachment draws an attachment this library does not render (anything but `image`/`gif`/
 *   `audio`: video, documents); null = a neutral "Attachment" line in the bubble.
 * @property onOpenImage a tapped picture (a full-screen viewer); null = pictures are not tappable.
 * @property systemText the words of a system line from its marker key; null or a null answer =
 *   "System message".
 */
@Immutable
public class ChatThreadSlots(
    public val composerLeading: (@Composable () -> Unit)? = null,
    public val composerIdle: (@Composable () -> Unit)? = null,
    public val attachment: (@Composable (message: ChatMessage, attachment: AttachmentResponse) -> Unit)? = null,
    public val onOpenImage: ((message: ChatMessage, attachment: AttachmentResponse) -> Unit)? = null,
    public val systemText: ((marker: String) -> String?)? = null,
) {
    /** The empty slot set. */
    public companion object {
        /** No slot filled. */
        public val None: ChatThreadSlots = ChatThreadSlots()
    }
}

/** The thread slots of the subtree. */
public val LocalChatThreadSlots: ProvidableCompositionLocal<ChatThreadSlots> = staticCompositionLocalOf { ChatThreadSlots.None }

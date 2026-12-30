package stapel.chat.ui

import stapel.ui.skin.AvatarSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.datetime.TimeZone
import stapel.chat.api.model.AttachmentResponse
import stapel.chat.api.model.ConversationResponse
import stapel.chat.model.ChatMessage
import stapel.chat.people.ChatPeopleDirectory
import stapel.image.StapelImage
import stapel.ui.StapelIcon
import stapel.ui.skin.IconButtonSpec
import kotlin.time.Instant

/**
 * A person as the chat draws them.
 *
 * @property name the display name.
 * @property avatar their picture, or null (initials are drawn).
 * @property subtitle a short line the app adds after the name in a group thread's author line (what the
 *   person is in this room: a unit, a role), resolved by the app in the person's language; null or blank
 *   draws the name alone. Never shown where only the name fits (quotes, typing, list previews).
 */
@Immutable
public class ChatPerson(
    public val name: String,
    public val avatar: StapelImage? = null,
    public val subtitle: String? = null,
)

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
 * Where the people picker of the subtree finds people. Null (the default) = the list offers no "New
 * message"; `StapelChat.openDirect` and links to a person work without it.
 */
public val LocalChatPeopleDirectory: ProvidableCompositionLocal<ChatPeopleDirectory?> = staticCompositionLocalOf { null }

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
 * One action the app adds to the message menu (a "Report", a "Forward"): drawn after the built-in
 * items, in the same menu in every skin, also in a read-only (closed) room where reply, edit and delete
 * are not offered, so a person can still act on what they read.
 *
 * @property id a stable name for analytics and the test tag (`chat.menu.action.<id>`); never message
 *   text or a person's id.
 * @property label the visible label and accessible name; resolved by the app, in composition, in the
 *   person's language.
 * @property icon an optional leading glyph.
 * @property destructive drawn in the error role.
 * @property visible whether the action is offered for a message: `mine` is true for the viewer's own
 *   message; the message says whether it is hidden. Default: every message that is not hidden.
 * @property onClick runs with the message the menu was opened on; the menu then closes.
 */
@Immutable
public class ChatMessageAction(
    public val id: String,
    public val label: String,
    public val onClick: (message: ChatMessage) -> Unit,
    public val icon: StapelIcon? = null,
    public val destructive: Boolean = false,
    public val visible: (message: ChatMessage, mine: Boolean) -> Boolean = { message, _ -> !message.hidden },
)

/**
 * What the thread leaves to the app. Each null slot draws nothing; none of them is faked.
 *
 * @property composerLeading drawn before the composer pill in place of the attach island (an island of the app's own).
 * @property composerIdle drawn in the send button's place while the composer is empty; when filled it
 *   replaces the built-in voice button ([LocalChatAudio]).
 * @property attachment draws an attachment this library does not render (anything but `image`/`gif`/
 *   `audio`: video, documents); null = a chip with the file's name and type. Check
 *   `attachment.isLinkWithheld` (stapel.chat.model): the server gave no link, so there is nothing to open.
 * @property onOpenImage a tapped picture (a full-screen viewer); null = the library's own viewer. A picture that
 *   has nothing to load is a chip and is not tappable.
 * @property systemText the words of a system line from its marker key; null or a null answer =
 *   "System message".
 * @property messageActions actions the app adds to every message's menu ([ChatMessageAction]), after
 *   the built-in ones.
 * @property systemLineAction what tapping a system line does, from its marker key (a notice that names
 *   something the app can open, e.g. a record created from the conversation); null, or a null answer
 *   for a marker = the line is plain text, not tappable. A tappable line is a button in the accent colour,
 *   tagged `ChatTestTags.systemLine(messageId)`.
 * @property headerActions the app's buttons at the end of the thread's header (a call, a search); called in
 *   composition with the conversation (null until it is known), so it can read state and answer by kind.
 *   The skin draws them like any top bar action; up to three fit a phone. Under an app chrome that owns the
 *   title they stay as a row above the messages. Null, or an empty answer = no actions.
 * @property headerAvatar the header's avatar, called in composition with the conversation (null until it is
 *   known): a room's own picture or icon. Null, or a null answer = the default: the other person of a direct
 *   conversation, a room glyph for any other, none while the conversation is not known. The header draws the
 *   spec as given, its test tag included.
 */
@Immutable
public class ChatThreadSlots(
    public val composerLeading: (@Composable () -> Unit)? = null,
    public val composerIdle: (@Composable () -> Unit)? = null,
    public val attachment: (@Composable (message: ChatMessage, attachment: AttachmentResponse) -> Unit)? = null,
    public val onOpenImage: ((message: ChatMessage, attachment: AttachmentResponse) -> Unit)? = null,
    public val systemText: ((marker: String) -> String?)? = null,
    public val messageActions: List<ChatMessageAction> = emptyList(),
    public val systemLineAction: ((marker: String) -> (() -> Unit)?)? = null,
    public val headerActions: (@Composable (conversation: ConversationResponse?) -> List<IconButtonSpec>)? = null,
    public val headerAvatar: (@Composable (conversation: ConversationResponse?) -> AvatarSpec?)? = null,
) {
    /** The empty slot set. */
    public companion object {
        /** No slot filled. */
        public val None: ChatThreadSlots = ChatThreadSlots()
    }
}

/** The thread slots of the subtree. */
public val LocalChatThreadSlots: ProvidableCompositionLocal<ChatThreadSlots> = staticCompositionLocalOf { ChatThreadSlots.None }

package stapel.chat.ui

import androidx.compose.runtime.Composable
import kotlinx.serialization.Serializable
import stapel.navigation.DestinationId
import stapel.navigation.NavIcons
import stapel.navigation.PathCodec
import stapel.navigation.Placement
import stapel.navigation.Route
import stapel.navigation.RouteAddress
import stapel.navigation.Surface
import stapel.navigation.compose.NavContribution
import stapel.navigation.compose.ScreenScope
import stapel.navigation.compose.navContribution

/** Ids of what this library contributes to navigation; equal to the web pair's manifest ids. */
public object ChatNavIds {
    /** The conversations (web `chat`): the list, and one thread inside it. */
    public val Conversations: DestinationId = DestinationId("chat.conversations")
}

/**
 * Route of `chat.conversations`: the list, the thread of [conversationId], or the direct conversation with
 * [userId]. The web pair has one destination with the thread inside it; a phone shows one of the two at a
 * time.
 *
 * Addresses: `/chat` the list, `/chat?c=<conversation id>` a thread, `/chat?u=<user id>` the direct
 * conversation with a person (opened or found, then its thread takes the entry's place), each thread with
 * an optional `message=<message id>` to scroll to. `/chat/<conversation id>?message=<message id>`, the link
 * a message notification carries, is an alias that opens the same screens ([CHAT_LINK_ALIAS]).
 *
 * @property conversationId the open conversation, or null.
 * @property userId the person whose direct conversation to open; not read when [conversationId] is set.
 * @property messageId the message to bring into view in the thread, or null.
 */
@Serializable
public data class ChatRoute(
    val conversationId: String? = null,
    val userId: String? = null,
    val messageId: String? = null,
) : Route

/** The path a message notification links to, beside the canonical `/chat?c=<id>`. */
public const val CHAT_LINK_ALIAS: String = "/chat/:conversationId"

/** Maven coordinates of this library without version (the manifest's `package`). */
public const val CHAT_UI_ARTIFACT: String = "io.github.usestapel:stapel-chat-ui"

private val ChatCodec: PathCodec<ChatRoute> = PathCodec(
    parse = { path, query ->
        fun value(name: String) = query[name]?.firstOrNull()?.takeIf { it.isNotBlank() }
        val conversation = path["conversationId"] ?: value("c")
        val person = if (conversation == null) value("u") else null
        ChatRoute(conversation, person, if (conversation != null || person != null) value("message") else null)
    },
    format = { r ->
        val target = r.conversationId?.let { "c" to it } ?: r.userId?.let { "u" to it }
        val message = r.messageId?.takeIf { target != null }?.let { "message" to it }
        RouteAddress(query = listOfNotNull(target, message).associate { (k, v) -> k to listOf(v) })
    },
)

/**
 * This library's navigation contribution: `chat.conversations` (`chat`, top, members, order 25, label
 * `chat.nav.conversations`, icon `message`), equal to the web pair's manifest.
 *
 * @param version this library's version (the manifest's `version`).
 */
public fun chatNavContribution(version: String, conversations: @Composable ScreenScope.(ChatRoute) -> Unit): NavContribution =
    navContribution(CHAT_UI_ARTIFACT, version) {
        destination<ChatRoute>(
            id = ChatNavIds.Conversations.value,
            path = "chat",
            labelKey = ChatStrings.NavConversations.key,
            icon = NavIcons.Message,
            codec = ChatCodec,
            placement = Placement.Top,
            menuVisibleDefault = true,
            requiresAuth = true,
            surface = Surface.Member,
            order = 25,
            aliases = listOf(CHAT_LINK_ALIAS),
            content = conversations,
        )
    }

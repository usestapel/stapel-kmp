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
 * Route of `chat.conversations`: the list, or the thread of [conversationId] (query `c`). The web pair
 * has one destination with the thread inside it; a phone shows one of the two at a time.
 *
 * @property conversationId the open conversation, or null for the list.
 */
@Serializable
public data class ChatRoute(val conversationId: String? = null) : Route

/** Maven coordinates of this library without version (the manifest's `package`). */
public const val CHAT_UI_ARTIFACT: String = "io.github.usestapel:stapel-chat-ui"

private val ChatCodec: PathCodec<ChatRoute> = PathCodec(
    parse = { _, query -> ChatRoute(query["c"]?.firstOrNull()?.takeIf { it.isNotBlank() }) },
    format = { r -> RouteAddress(query = r.conversationId?.let { mapOf("c" to listOf(it)) } ?: emptyMap()) },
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
            content = conversations,
        )
    }

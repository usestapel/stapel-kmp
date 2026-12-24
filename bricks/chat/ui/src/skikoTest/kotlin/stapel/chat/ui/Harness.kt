package stapel.chat.ui

import stapel.chat.api.model.ParticipantResponseRole
import stapel.chat.api.model.LastMessageResponseKind
import stapel.chat.api.model.ConversationResponseKind
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.datetime.TimeZone
import stapel.chat.api.model.ConversationResponse
import stapel.chat.api.model.LastMessageResponse
import stapel.chat.api.model.ParticipantResponse
import stapel.chat.model.ChatMessage
import stapel.chat.model.OutboxEntry
import stapel.chat.presentation.ThreadItem
import stapel.chat.presentation.ThreadViewState
import stapel.chat.thread.ThreadState
import stapel.i18n.CoreUiBundle
import stapel.i18n.StapelStrings
import stapel.realtime.StreamState
import stapel.realtime.StreamStatus
import stapel.result.text.ErrorTextResolver
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.LocalStapelErrorText
import stapel.ui.StapelInput
import stapel.ui.StapelTheme
import stapel.ui.material3.Material3Skin
import stapel.ui.material3.StapelMaterialTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

enum class TestSkin { Foundation, Material3 }

class Harness {
    var skin by mutableStateOf(TestSkin.Foundation)
    var locale by mutableStateOf("en")
    var fontScale by mutableStateOf(1f)
    var input by mutableStateOf(StapelInput.Touch)
    var content by mutableStateOf<@Composable () -> Unit>({})

    @Composable
    fun Render() {
        key(skin, locale, input) {
            val strings = remember { StapelStrings { initialLocale = locale; register(CoreUiBundle); register(ChatUiBundle) } }
            val layout = stapelLayout(StapelDefaultTokens, 360.dp, input = input, platformTouchFloor = 48.dp)
            val base = LocalDensity.current
            CompositionLocalProvider(
                LocalStapelErrorText provides ErrorTextResolver(chatErrorCatalogs()),
                LocalDensity provides Density(base.density, fontScale),
                LocalChatPeople provides people,
                LocalChatClock provides ChatClock(NOW, TimeZone.UTC),
            ) {
                val body: @Composable () -> Unit = { Box(Modifier.size(360.dp, 720.dp).testTag("test.root")) { content() } }
                if (skin == TestSkin.Material3) {
                    StapelMaterialTheme(mode = ThemeMode.Light, skin = Material3Skin, strings = strings, layout = layout, content = body)
                } else {
                    StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, strings = strings, layout = layout, content = body)
                }
            }
        }
    }
}

@OptIn(ExperimentalTestApi::class)
fun ComposeUiTest.harness(content: @Composable () -> Unit = {}): Harness {
    val h = Harness()
    h.content = content
    setContent { h.Render() }
    return h
}

@OptIn(ExperimentalTestApi::class)
fun ComposeUiTest.eachSkinAndLocale(h: Harness, block: (TestSkin, String) -> Unit) {
    for (s in TestSkin.entries) for (l in listOf("en", "ru")) {
        h.skin = s
        h.locale = l
        waitForIdle()
        block(s, l)
    }
}

class Events<E> {
    val all = mutableListOf<E>()
    val sink: (E) -> Unit = { all += it }
}

const val ME = "u-me"
const val ANA = "u-ana"
val NOW: Instant = Instant.parse("2026-11-30T14:20:00Z")

val people: ChatPeople = object : ChatPeople {
    @Composable
    override fun person(userId: String): ChatPerson? = if (userId == ANA) ChatPerson("Ana Lima") else null
}

fun conversation(id: String = "c1", peer: String = ANA, unread: Int = 0, title: String? = null) = ConversationResponse(
    id = id, kind = ConversationResponseKind.Direct, scopeKey = "t", supportStatus = "", lastSeq = 3, unreadCount = unread, createdAt = NOW - 90.minutes,
    updatedAt = NOW - 5.minutes, title = title,
    lastMessage = LastMessageResponse(seq = 3, kind = LastMessageResponseKind.Text, createdAt = NOW - 5.minutes, senderId = ME, bodyPreview = "see you"),
    participants = listOf(ParticipantResponse(ME, ParticipantResponseRole.Member, 3), ParticipantResponse(peer, ParticipantResponseRole.Member, 2, online = true)),
)

fun message(seq: Long, sender: String, body: String, replyTo: String? = null) =
    ChatMessage("m$seq", "c1", sender, seq, seq, "text", body, replyTo = replyTo, createdAt = NOW - (10 - seq).minutes)

fun thread(
    messages: List<ChatMessage> = listOf(message(1, ANA, "Hi there"), message(2, ME, "Hello Ana")),
    pending: List<OutboxEntry> = emptyList(),
    hasOlder: Boolean = false,
    stream: StreamStatus? = StreamStatus("s", StreamState.Live),
): ThreadViewState = ThreadViewState(
    thread = ThreadState("c1", messages = messages, pending = pending, conversation = conversation(), hasOlder = hasOlder, stream = stream, shown = true),
    items = messages.map { ThreadItem.Message(it, it.senderId == ME, false) } + pending.map { ThreadItem.Pending(it) },
    viewer = ME,
)

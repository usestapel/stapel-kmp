package stapel.chat.ui.di

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import org.koin.core.module.Module
import stapel.app.di.BrickAxis
import stapel.app.di.BrickContext
import stapel.app.di.StapelBrick
import stapel.chat.ChatConfig
import stapel.chat.StapelChat
import stapel.chat.di.chatModule
import stapel.audio.AudioPlayers
import stapel.audio.AudioRecorder
import stapel.chat.ui.ChatAudio
import stapel.chat.ui.ChatConversations
import stapel.chat.ui.LocalChatAudio
import stapel.chat.ui.LocalChatImageEditRenderer
import stapel.image.edit.ImageEditRenderer
import stapel.image.editor.ImageEditorBundle
import stapel.chat.upload.ChatUploadsFactory
import stapel.wire.ActiveAccount
import stapel.wire.MediaUploader
import kotlin.time.Duration
import stapel.chat.ui.ChatPeople
import stapel.chat.ui.ChatPresenterFactory
import stapel.chat.ui.ChatScreens
import stapel.chat.ui.ChatThreadSlots
import stapel.chat.ui.ChatUiBundle
import stapel.chat.ui.DefaultChatScreens
import stapel.chat.people.ChatPeopleDirectory
import stapel.chat.ui.LocalChatPeople
import stapel.chat.ui.LocalChatPeopleDirectory
import stapel.chat.ui.LocalChatScreens
import stapel.chat.ui.LocalChatThreadSlots
import stapel.chat.ui.ProvideChatClock
import stapel.chat.ui.chatErrorCatalogs
import stapel.chat.ui.chatNavContribution
import stapel.chat.ui.generated.StapelBuildInfo
import stapel.i18n.I18nBundle
import stapel.mvi.compose.PresenterFactory
import stapel.navigation.compose.NavContribution
import stapel.permissions.Permissions
import stapel.realtime.RealtimeConfig
import stapel.realtime.di.realtimeModule
import stapel.result.text.ErrorCatalog
import stapel.runtime.TimeZoneProvider
import kotlin.time.Clock

/**
 * The chat brick, for `stapelApp { bricks(AuthBrick(), ChatBrick()) }`: [chatModule] (and the realtime
 * client it runs on, unless the app installs its own), the `chat.conversations` destination bound to
 * the app's [StapelChat], the chat strings and error texts, and the chat presenters. It owns no
 * session: install it with a sign-in owner (the auth brick).
 *
 * @param people names the participants (the chat backend knows ids only); without one every name is
 *   "Name unavailable".
 * @param peopleOf builds the people seam from the app's graph when it composes (a profiles library bound
 *   by another brick, which does not exist yet when the descriptor is constructed); wins over [people].
 * @param slots what the thread leaves to the app (attach and voice buttons, other attachments, a
 *   picture viewer, system line words).
 * @param realtime the realtime client's tuning; null when the app installs `realtimeModule()` itself.
 * @param pageSize messages per history page.
 * @param screens the screen table (replace single screens by delegation to [DefaultChatScreens]).
 * @param maxVoiceDuration the longest voice message ([ChatAudio.maxDuration]).
 * @param onOpenSettings opens this app's page in the system settings (offered after the microphone was
 *   refused for good); null = the explanation is shown without the action. Only the fallback: with the
 *   permissions layer in the graph its refusal step opens the settings.
 * @param directoryOf builds, from the app's graph when it composes, the directory the people picker finds
 *   people in; null = the list offers no "New message" (links to a person and `StapelChat.openDirect` work
 *   without it).
 * @param sendPictures pictures can be sent (also needs an upload queue or a `MediaUploader`, and the server's
 *   `attachments`). False: no attach button, and the presenter refuses a picture; received ones are shown.
 * @param sendVoice voice messages can be recorded and sent (also needs a recorder, a `MediaUploader`, and the
 *   server's `attachments`). False: no voice button, the microphone is never asked for, and the presenter refuses
 *   a recording; received ones play through the bound `AudioPlayers`. MODULE.md: how to ship without the
 *   microphone permission.
 * @param attachmentRetryLimit how long a send is retried while the server cannot check its attachment, before it is
 *   marked not sent (`ChatConfig.attachmentRetryLimit`; `Duration.INFINITE` = without end).
 *
 * Voice messages need the app's `AudioRecorder` and `AudioPlayers` (stapel-audio-platform's
 * `audioModule()`) and a `MediaUploader` (stapel-cdn's `cdnModule()`) in the graph; without a recorder
 * no voice button is shown, without players voice bubbles do not play, without an uploader nothing is
 * recorded. Pictures use the bound `ChatUploadsFactory`, else a queue over the `MediaUploader`. With an
 * `ImageEditRenderer` in the graph (stapel-image-codec's `imageCodecModule()`) one picked picture opens
 * the preview with crop and drawing before it is sent, and a staged picture can be re-edited; without
 * one, pictures are staged as they are. With the permissions layer in the graph (`Permissions`, bound by
 * stapel-permissions-platform's `permissionsModule()`, drawn by `StapelPermissionsHost` at the app root)
 * the voice button requests [stapel.chat.ui.ChatVoicePermission] through it; without it the recorder's
 * own permission API is used.
 *
 * Realtime hosts: chat sockets open beside the environment's `chat` endpoint (`https` → `wss` on the same
 * host and port), and that origin receives credentials by default. A chat service on another host than the
 * rest of the API is therefore just the environment's `chat` entry. Sockets on another host than the chat
 * REST API have no setting here: the app replaces the bound [StapelChat] (`stapelApp { overrides(…) }`) with
 * one whose `ChatConfig.socketBaseUrl` names that host, passes `realtime = null`, and installs
 * `realtimeModule(origins = apiOrigins(environment, extraOrigins = setOf("https://rt.example.com")))`
 * (stapel-realtime). `realtimeModule(origins = …)` alone only admits an origin; it moves no socket.
 * A replaced [StapelChat] carries [sendPictures], [sendVoice] and [attachmentRetryLimit] in its own `ChatConfig`.
 */
public class ChatBrick(
    private val people: ChatPeople = ChatPeople.None,
    private val slots: ChatThreadSlots = ChatThreadSlots.None,
    private val realtime: RealtimeConfig? = RealtimeConfig(),
    private val pageSize: Int = 50,
    private val screens: ChatScreens = DefaultChatScreens,
    private val maxVoiceDuration: Duration = ChatAudio.DefaultMaxDuration,
    private val onOpenSettings: (() -> Unit)? = null,
    private val peopleOf: ((BrickContext) -> ChatPeople)? = null,
    private val directoryOf: ((BrickContext) -> ChatPeopleDirectory)? = null,
    private val sendPictures: Boolean = true,
    private val sendVoice: Boolean = true,
    private val attachmentRetryLimit: Duration = ChatConfig.DefaultAttachmentRetryLimit,
) : StapelBrick {
    /** `chat`, the backend library key. */
    override val key: String = "chat"

    /** [ChatUiBundle] and the picture editor's [ImageEditorBundle] (en, ru). */
    override val strings: List<I18nBundle> = listOf(ChatUiBundle, ImageEditorBundle)

    /** The contract's English texts and the Russian catalog ([chatErrorCatalogs]). */
    override val errorCatalogs: List<ErrorCatalog> = chatErrorCatalogs()

    /** `sendPictures` and `sendVoice`, on by default. */
    override val axes: List<BrickAxis> = listOf(
        BrickAxis("sendPictures", default = true, value = sendPictures),
        BrickAxis("sendVoice", default = true, value = sendVoice),
    )

    /** `realtimeModule(realtime)` (unless null) and `chatModule(pageSize, sendPictures, sendVoice, attachmentRetryLimit)`. */
    override fun modules(): List<Module> =
        listOfNotNull(realtime?.let { realtimeModule(it) }, chatModule(pageSize, sendPictures, sendVoice, attachmentRetryLimit))

    /** `chat.conversations` over the app's [StapelChat], drawn through [screens]. */
    override fun navigation(context: BrickContext): NavContribution = chatNavContribution(StapelBuildInfo.VERSION) { route ->
        val chat = remember(context) { context.koin.get<StapelChat>() }
        val clock = remember(context) { context.koin.get<Clock>() }
        val zones = remember(context) { context.koin.get<TimeZoneProvider>() }
        val audio = remember(context) {
            ChatAudio(
                // Playing what others sent never depends on the recorder.
                recorder = (if (sendVoice) context.koin.getOrNull<AudioRecorder>() else null) ?: AudioRecorder.None,
                players = context.koin.getOrNull<AudioPlayers>() ?: AudioPlayers.None,
                maxDuration = maxVoiceDuration,
                onOpenSettings = onOpenSettings,
                permissions = context.koin.getOrNull<Permissions>(),
            )
        }
        val uploads = remember(context) {
            if (!sendPictures) {
                null
            } else {
                context.koin.getOrNull<ChatUploadsFactory>()
                    ?: context.koin.getOrNull<MediaUploader>()?.let { ChatUploadsFactory.over(it, context.koin.get<ActiveAccount>()) }
            }
        }
        val renderer = remember(context) { context.koin.getOrNull<ImageEditRenderer>() }
        val names = remember(context) { peopleOf?.invoke(context) ?: people }
        val directory = remember(context) { directoryOf?.invoke(context) }
        CompositionLocalProvider(
            LocalChatPeopleDirectory provides directory,
            LocalChatImageEditRenderer provides renderer,
            LocalChatScreens provides screens,
            LocalChatPeople provides names,
            LocalChatThreadSlots provides slots,
            LocalChatAudio provides audio,
        ) {
            ProvideChatClock(clock, zones) { ChatConversations(chat, route, uploads) }
        }
    }

    /** [ChatPresenterFactory] over the app's [StapelChat], chained before [next]. */
    override fun presenters(context: BrickContext, next: PresenterFactory): PresenterFactory =
        ChatPresenterFactory(context.koin.get<StapelChat>(), next)
}

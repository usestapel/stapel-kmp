package shop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.core.Koin
import org.koin.core.module.Module
import shop.generated.APP_SKIN
import shop.theme.AppTokens
import stapel.app.di.AppTheme
import stapel.app.di.BrickContext
import stapel.app.di.StapelApp
import stapel.chat.ui.ChatPeople
import stapel.chat.ui.ChatPerson
import stapel.chat.people.ChatContact
import stapel.chat.people.ChatPeopleAnswer
import stapel.chat.people.ChatPeopleDirectory
import stapel.di.StapelQualifiers
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionScenario
import stapel.permissions.PermissionStatus
import stapel.permissions.Permissions
import stapel.permissions.ScenarioPurpose
import stapel.permissions.microphone.Microphone
import stapel.permissions.notifications.Notifications
import stapel.permissions.platform.PhotosPick
import stapel.permissions.platform.di.permissionsModule
import stapel.permissions.ui.StapelPermissionsHost
import stapel.profiles.StapelProfiles
import stapel.profiles.model.ConnectionKind
import stapel.profiles.model.Person
import stapel.result.StapelResult
import stapel.result.state.Resource
import stapel.runtime.StapelLogger
import stapel.runtime.info
import stapel.ui.StapelTheme
import stapel.ui.glass.GlassSkin
import stapel.ui.material3.StapelMaterialTheme

/** The two skins the scaffold offers; the build picks one (`-Pstapel.skin=glass|material`, default glass). */
enum class ShopSkin { Glass, Material }

/** The skin this build mounts: generated from the Gradle property `stapel.skin` (shared/build.gradle.kts). */
val SHOP_SKIN: ShopSkin = if (APP_SKIN == "material") ShopSkin.Material else ShopSkin.Glass

/**
 * The app's theme: [SHOP_SKIN] over the tokens of `stapel.theme.json`, with the permissions layer's host
 * mounted once at the root (inside the theme: its prompt is the skin's dialog).
 */
internal fun shopTheme(permissions: () -> Permissions?): AppTheme = { content ->
    val body: @Composable () -> Unit = {
        Box(Modifier.fillMaxSize()) {
            content()
            permissions()?.let { StapelPermissionsHost(it) }
        }
    }
    when (SHOP_SKIN) {
        ShopSkin.Glass -> StapelTheme(skin = GlassSkin, tokens = AppTokens, content = body)
        ShopSkin.Material -> StapelMaterialTheme(tokens = AppTokens, content = body)
    }
}

/**
 * Push's notification prompt, asked by a deliberate act (the home screen's button): essential, the
 * layer's ask step then the system's prompt; refused, the layer's refusal step every time.
 */
val ShopPushOnTap: PermissionScenario = PermissionScenario("shop.push.button", PermissionKind.Notifications, ScenarioPurpose.Essential)

/**
 * Push's notification prompt after sign-in: opportunistic (its own 24-hour cooldown per step, the
 * refusal evolving soft → destructive with "don't show again"), never at launch for a signed-out person.
 */
val ShopPushAfterSignIn: PermissionScenario = PermissionScenario("shop.push.after_sign_in", PermissionKind.Notifications, ScenarioPurpose.Opportunistic)

/**
 * The permissions layer. The kinds this app asks for answer through their own artifacts, which are the
 * app's dependencies: notifications (push, `stapel-permissions-notifications`), the microphone (the chat's
 * voice messages, `stapel-permissions-microphone`) and the system photo picker (no permission, in
 * `stapel-permissions-platform`). On iOS only those kinds' frameworks are linked. Their declarations:
 * androidApp's manifest (`POST_NOTIFICATIONS`, `RECORD_AUDIO`) and iosApp's Info.plist
 * (`NSMicrophoneUsageDescription`).
 */
internal fun shopPermissionsModule(): Module = permissionsModule()

/** The kinds [shopPermissionsModule] names, for the start-up marker. */
internal val SHOP_PERMISSION_KINDS: List<PermissionKind> = listOf(PermissionKind.Notifications, PermissionKind.Microphone, PermissionKind.PhotosPick)

/**
 * The app-level wiring that needs the built graph: the start-up marker naming each kind's status
 * (`shop.permissions notifications=… microphone=… photos.pick=…` — the iOS smoke fails on `Misconfigured`), and
 * once more when a kind the system was silent on (`Unknown`) is answered late.
 * Push's opportunistic prompt once per sign-in is the device builds' ([bindDevice]).
 */
internal fun bindShopPermissions(app: StapelApp) {
    val permissions = app.koin.getOrNull<Permissions>() ?: return
    val scope = app.koin.get<CoroutineScope>(StapelQualifiers.AppScope)
    val logger = app.koin.get<StapelLogger>()
    scope.launch {
        val first = SHOP_PERMISSION_KINDS.associateWith { kind -> permissions.status(kind) }
        fun mark(statuses: Map<PermissionKind, PermissionStatus>) = logger.info("shop.permissions") {
            "shop.permissions " + SHOP_PERMISSION_KINDS.joinToString(" ") { "${it.id}=${statuses[it]}" }
        }
        mark(first)
        if (PermissionStatus.Unknown in first.values) {
            mark(permissions.system.statuses.first { now -> SHOP_PERMISSION_KINDS.none { now[it] == PermissionStatus.Unknown } })
        }
    }
}

/**
 * The chat's people from the profiles brick: a participant's public profile (name and avatar), loaded
 * through the profiles cache. An empty display name is "not known" (the chat says "Name unavailable").
 */
internal class ProfilesChatPeople(private val koin: Koin) : ChatPeople {
    private val profiles: StapelProfiles? by lazy { koin.getOrNull<StapelProfiles>() }

    @Composable
    override fun person(userId: String): ChatPerson? {
        val repo = profiles ?: return null
        val flow = remember(repo, userId) { repo.people.profile(userId) }
        val state by flow.collectAsState(Resource.Loading)
        val profile = (state as? Resource.Ready)?.data ?: return null
        return profile.displayName.takeIf { it.isNotBlank() }?.let { ChatPerson(it, profile.avatar) }
    }
}

/** [ProfilesChatPeople] over the brick context's graph (the chat brick's `peopleOf`). */
internal fun profilesChatPeople(context: BrickContext): ChatPeople = ProfilesChatPeople(context.koin)

/**
 * The people picker's directory from the profiles brick: whom the viewer follows, then their followers.
 * The profiles service has no search over people, so the two lists are loaded whole (through the profiles
 * cache) and filtered here; an app with its own directory asks its server instead.
 */
internal fun profilesChatDirectory(context: BrickContext): ChatPeopleDirectory = ChatPeopleDirectory { query, _ ->
    val connections = context.koin.getOrNull<StapelProfiles>()?.connections ?: return@ChatPeopleDirectory ChatPeopleAnswer.NoPermission
    val people = mutableListOf<Person>()
    for (kind in listOf(ConnectionKind.Following, ConnectionKind.Followers)) {
        when (val r = connections.load(kind)) {
            is StapelResult.Ok -> people += r.value
            is StapelResult.Err -> return@ChatPeopleDirectory ChatPeopleAnswer.Failed(r.error)
        }
    }
    ChatPeopleAnswer.Page(contactsMatching(people, query))
}

/** [people] as contacts, each once, those whose name contains every word of [query]. */
internal fun contactsMatching(people: List<Person>, query: String): List<ChatContact> {
    val words = query.split(' ').filter { it.isNotBlank() }
    return people.distinctBy { it.userId }
        .map { ChatContact(it.userId, it.profile?.displayName.orEmpty(), avatar = it.profile?.avatar) }
        .filter { contact -> words.all { contact.name.contains(it, ignoreCase = true) } }
}

package stapel.profiles.ui.demo

import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import kotlinx.io.Buffer
import stapel.image.DownscalePolicy
import stapel.image.ImageSource
import stapel.image.KeepReason
import stapel.image.PixelSize
import stapel.image.PreparedImage
import stapel.image.edit.ImageEdit
import stapel.image.edit.ImageEditRenderer
import stapel.image.edit.WorkingCopy
import stapel.image.editor.EditablePicture
import stapel.image.editor.ImageEditorBundle
import stapel.profiles.ui.AvatarCropOverlay
import stapel.navigation.DestinationId
import stapel.navigation.NavIcons
import stapel.profiles.error.ProfilesError
import stapel.profiles.model.ConnectionKind
import stapel.profiles.model.RelationshipStatus
import stapel.profiles.presentation.ConnectionsState
import stapel.profiles.presentation.ContactsState
import stapel.profiles.presentation.LanguageCatalogueState
import stapel.profiles.presentation.PendingVerification
import stapel.profiles.presentation.ProfileSettingsState
import stapel.profiles.presentation.PublicProfileState
import stapel.profiles.testing.ProfilesSamples
import stapel.profiles.ui.ConnectionsScreen
import stapel.profiles.ui.ContactsScreen
import stapel.profiles.ui.LanguageScreen
import stapel.profiles.ui.NotificationsScreen
import stapel.profiles.ui.ProfileSettingsScreen
import stapel.profiles.ui.ProfilesUiBundle
import stapel.profiles.ui.PublicProfileScreen
import stapel.profiles.ui.SettingsSection
import stapel.profiles.ui.profilesErrorCatalogs
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.result.ServerRefusal
import stapel.result.TransportFailure
import stapel.result.text.ErrorTextResolver
import stapel.showcase.Story
import stapel.showcase.StoryCatalog
import stapel.showcase.StoryEnvironment
import stapel.showcase.StoryKind
import stapel.showcase.StoryScope
import stapel.showcase.StoryState
import stapel.showcase.StoryTarget
import stapel.ui.LocalStapelErrorText

private fun profiles(id: String, title: String, group: String, screen: String, states: List<StoryState> = emptyList(), content: @Composable StoryScope.() -> Unit): Story =
    Story(id, title, group, StoryKind.Screen, states = states, covers = setOf(StoryTarget.Screen(screen)), content = content)

private val ru = listOf(StoryState.Default, StoryState("ru", "Russian", locale = "ru"))

private fun refusal(code: String, status: Int, vararg params: Pair<String, String>) =
    ProfilesError.of(ServerRefusal(ErrorEnvelope(ErrorCode(code), status, ErrorParams(params.toMap()))))

private val sections = listOf(
    SettingsSection(DestinationId("profiles.language"), "profiles.nav.language", NavIcons.Message),
    SettingsSection(DestinationId("profiles.notifications"), "profiles.nav.notifications", NavIcons.Bell),
    SettingsSection(DestinationId("profiles.contacts"), "profiles.nav.contacts", NavIcons.Message),
)

private val me = ProfilesSamples.me
private val ready = ProfileSettingsState(profile = me, loading = false, canUploadAvatar = true)

private val profilesStories: List<Story> = listOf(
    profiles("settings.ready", "Settings", "Settings", "Settings", ru) {
        ProfileSettingsScreen(ready, sections, { event(it.toString()) }, { event("open $it") }, { event("pick avatar") })
    },
    profiles("settings.avatar_crop", "Settings, a new avatar being cropped", "Settings", "Settings", ru) {
        val picture = remember { EditablePicture(ImageSource("me.jpg", "image/jpeg", 0) { Buffer() }, portrait(), PixelSize(1200, 1600)) }
        Box {
            ProfileSettingsScreen(ready, sections, { event(it.toString()) }, { event("open $it") }, { event("pick avatar") })
            AvatarCropOverlay(picture, StoryRenderer, { event("upload ${it.fileName}") }, { event("cancel") })
        }
    },
    profiles("settings.loading", "Settings, loading", "Settings", "Settings") {
        ProfileSettingsScreen(ProfileSettingsState(), sections, { event(it.toString()) }, { event("open $it") }, null)
    },
    profiles("settings.uploading", "Settings, avatar uploading", "Settings", "Settings") {
        ProfileSettingsScreen(ready.copy(uploading = true), sections, { event(it.toString()) }, { event("open $it") }, { event("pick avatar") })
    },
    profiles("settings.refused", "Settings, name refused", "Settings", "Settings") {
        ProfileSettingsScreen(ready.copy(saveError = refusal("error.400.display_name_emoji", 400)), sections, { event(it.toString()) }, { event("open $it") }, null)
    },
    profiles("settings.offline", "Settings, offline", "Settings", "Settings") {
        ProfileSettingsScreen(ProfileSettingsState(loading = false, loadError = ProfilesError.of(TransportFailure.Offline("demo"))), sections, { event(it.toString()) }, { event("open $it") }, null)
    },
    profiles("language.ready", "Language", "Settings", "Language", ru) {
        LanguageScreen(ready, LanguageCatalogueState(ProfilesSamples.languages, loading = false), { event(it.toString()) })
    },
    profiles("language.empty_catalogue", "Language, empty catalogue", "Settings", "Language") {
        LanguageScreen(ready.copy(profile = me.copy(useDeviceLanguage = true, appLanguage = null)), LanguageCatalogueState(emptyList(), loading = false), { event(it.toString()) })
    },
    profiles("notifications.ready", "Notifications", "Settings", "Notifications", ru) {
        NotificationsScreen(ready, { event(it.toString()) })
    },
    profiles("contacts.list", "Phone numbers", "Settings", "Contacts", ru) {
        ContactsScreen(ContactsState(contacts = ProfilesSamples.contacts, loading = false), { event(it.toString()) })
    },
    profiles("contacts.empty", "Phone numbers, none yet", "Settings", "Contacts") {
        ContactsScreen(ContactsState(contacts = ProfilesSamples.contacts.copy(contacts = emptyList()), loading = false), { event(it.toString()) })
    },
    profiles("contacts.verifying", "Phone numbers, SMS code", "Settings", "Contacts") {
        ContactsScreen(
            ContactsState(
                contacts = ProfilesSamples.contacts,
                loading = false,
                verification = PendingVerification(2, 300),
                error = refusal("error.400.contacts_invalid_code", 400, "attempts_remaining" to "2"),
            ),
            { event(it.toString()) },
        )
    },
    profiles("contacts.guest", "Phone numbers, guest account", "Settings", "Contacts") {
        ContactsScreen(ContactsState(loading = false, loadError = refusal("error.403.contacts_registration_required", 403)), { event(it.toString()) })
    },
    profiles("connections.followers", "Connections, followers", "People", "Connections", ru) {
        ConnectionsScreen(ConnectionsState(people = ProfilesSamples.people, loading = false), { event(it.toString()) }, { event("open $it") })
    },
    profiles("connections.blocked_empty", "Connections, nobody blocked", "People", "Connections") {
        ConnectionsScreen(ConnectionsState(kind = ConnectionKind.Blocked, people = emptyList(), loading = false), { event(it.toString()) }, { event("open $it") })
    },
    profiles("public.stranger", "Public profile, a stranger", "People", "PublicProfile", ru) {
        PublicProfileScreen(PublicProfileState(ProfilesSamples.person().userId, ProfilesSamples.person(), loading = false, signedIn = true), { event(it.toString()) }, pageActions = {})
    },
    profiles("public.following", "Public profile, followed", "People", "PublicProfile") {
        val p = ProfilesSamples.person(relationship = RelationshipStatus.Following)
        PublicProfileScreen(PublicProfileState(p.userId, p, loading = false, signedIn = true), { event(it.toString()) }, pageActions = {})
    },
    profiles("public.self", "Public profile, oneself", "People", "PublicProfile") {
        val p = ProfilesSamples.person(relationship = RelationshipStatus.Self)
        PublicProfileScreen(PublicProfileState(p.userId, p, loading = false, signedIn = true), { event(it.toString()) }, pageActions = {})
    },
    profiles("public.anonymous", "Public profile, signed out", "People", "PublicProfile") {
        val p = ProfilesSamples.person(relationship = RelationshipStatus.Unknown(null))
        PublicProfileScreen(PublicProfileState(p.userId, p, loading = false, signedIn = false), { event(it.toString()) }, pageActions = {})
    },
    profiles("public.not_found", "Public profile, no profile", "People", "PublicProfile") {
        PublicProfileScreen(PublicProfileState("ghost", loading = false, loadError = refusal("error.404.profile_not_found", 404)), { event(it.toString()) }, pageActions = {})
    },
)

/** Stories decode nothing and export nothing: the picture is drawn in code and handed over decoded. */
private object StoryRenderer : ImageEditRenderer {
    override suspend fun workingCopy(source: ImageSource, maxLongEdge: Int): WorkingCopy? = null

    override suspend fun render(source: ImageSource, edit: ImageEdit, policy: DownscalePolicy): PreparedImage = PreparedImage.kept(source, KeepReason.Unedited)
}

/** A portrait photo of a person against a wall, drawn in code (deterministic pixels, no decoding). */
private fun portrait(): ImageBitmap {
    val bitmap = ImageBitmap(300, 400)
    val canvas = Canvas(bitmap)
    canvas.drawRect(Rect(0f, 0f, 300f, 400f), Paint().apply { color = Color(0xFF90A4AE) })
    canvas.drawRect(Rect(0f, 300f, 300f, 400f), Paint().apply { color = Color(0xFF607D8B) })
    canvas.drawCircle(Offset(150f, 280f), 110f, Paint().apply { color = Color(0xFF3949AB) })
    canvas.drawCircle(Offset(150f, 150f), 62f, Paint().apply { color = Color(0xFFFFCC80) })
    canvas.drawRect(Rect(88f, 82f, 212f, 118f), Paint().apply { color = Color(0xFF5D4037) })
    return bitmap
}

/** What every profiles story needs around it: the profiles strings and error texts, en and ru. */
val profilesStoryEnvironment: StoryEnvironment = StoryEnvironment(
    bundles = listOf(ProfilesUiBundle, ImageEditorBundle),
    locales = listOf("en", "ru"),
    provide = { content -> CompositionLocalProvider(LocalStapelErrorText provides ErrorTextResolver(profilesErrorCatalogs())) { content() } },
)

/** The profiles catalogue of the showcase gallery. */
val storyCatalog: StoryCatalog = StoryCatalog("profiles", "Profiles", profilesStories, profilesStoryEnvironment)

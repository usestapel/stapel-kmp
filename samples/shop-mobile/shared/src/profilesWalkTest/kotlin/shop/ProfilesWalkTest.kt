package shop

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.io.Buffer
import coil3.ImageLoader
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.koin.dsl.module
import stapel.auth.StapelAuth
import stapel.auth.testing.AuthTags
import stapel.auth.testing.awaitTag
import stapel.auth.testing.signInWithMockOtp
import stapel.image.compose.di.stapelImagesModule
import stapel.profiles.StapelProfiles
import stapel.profiles.testing.ProfilesTags
import stapel.profiles.testing.chooseLanguage
import stapel.profiles.testing.openSettingsSection
import stapel.profiles.testing.renameInSettings
import stapel.image.editor.ImageConfirmTags
import stapel.image.editor.ImageEditorTags
import stapel.profiles.ui.AvatarPicker
import stapel.profiles.ui.SettingsRoute
import stapel.result.state.Resource
import stapel.session.vault.InMemoryTokenVault
import stapel.session.vault.TokenVault
import stapel.wire.FilePart
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The generated app with the profiles brick, walked like a person against a scaffolded stand with auth,
 * profiles and cdn (prototype posture) at PROFILES_WALK_BASE_URL: sign in with the mock code, open the
 * settings, rename, reach the auth security screen from inside the settings, choose a language, and
 * change the avatar through a picker (uploaded to stapel-cdn, stored, decoded with its variant ladder), see it
 * drawn through the app's image loader (fetched from the app's host with the bearer), and sign out (the
 * loader's caches emptied). Compiled in only with `-Pstapel.walk.profilesBaseUrl=<url>`;
 * runs on the JVM and on the iOS simulator.
 */
@OptIn(ExperimentalTestApi::class)
class ProfilesWalkTest {
    private val picker = AvatarPicker {
        val bytes = Base64.decode(PICTURE)
        FilePart("walk.png", "image/png", bytes.size.toLong()) { Buffer().apply { write(bytes) } }
    }

    @Test
    fun aCustomerSetsUpTheProfileFromTheSettings() = runComposeUiTest {
        val app = createShopApp(testPlatformContext(), testTarget, PROFILES_WALK_BASE_URL, avatarPicker = picker) {
            overrides(module { single<TokenVault> { InMemoryTokenVault() } })
            overrides(stapelImagesModule { diskCache(null) })
            global(false)
        }
        try {
            setContent { ShopApp(app) }
            signInWithMockOtp("walk+${Random.nextLong(1_000_000_000L)}@example.com")
            awaitTag("shop.home")

            // Settings: the container of profiles' sections and of auth's security screen.
            runOnIdle { checkNotNull(app.navigator.value).navigate(SettingsRoute) }
            awaitTag(ProfilesTags.SETTINGS)
            renameInSettings("Walker ${Random.nextInt(1000)}")
            openSettingsSection("auth.security", expectTag = AuthTags.SESSIONS)
            runOnIdle { checkNotNull(app.navigator.value).back() }
            awaitTag(ProfilesTags.SETTINGS)

            openSettingsSection("profiles.language", expectTag = ProfilesTags.LANGUAGE)
            chooseLanguage("ru")
            waitUntil(timeoutMillis = 20_000) {
                val ru = hasTestTag("${ProfilesTags.LANGUAGE_CHOICE}.ru")
                onAllNodes(ru and (isOn() or isSelected()), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            runOnIdle { checkNotNull(app.navigator.value).back() }
            awaitTag(ProfilesTags.SETTINGS)

            // The avatar: picked, uploaded to stapel-cdn (the app installs cdnModule()), stored with one PATCH;
            // the answer decodes with its variant ladder and the profile carries the image.
            val watcher = CoroutineScope(Dispatchers.Default)
            val avatarSeen = MutableStateFlow(false)
            val lastAvatarRef = MutableStateFlow<String?>(null)
            watcher.launch {
                app.koin.get<StapelProfiles>().me.me().collect {
                    val profile = (it as? Resource.Ready)?.data ?: return@collect
                    if (profile.avatar != null) {
                        lastAvatarRef.value = profile.avatarRef?.ref
                        avatarSeen.value = true
                    }
                }
            }
            // The stand's media log before this walk's picture (the same bytes hash to the same file every run).
            val seenBefore = MutableStateFlow(-1)
            watcher.launch { seenBefore.value = HttpClient().use { mediaSeen(it).size } }
            try {
                waitUntil(timeoutMillis = 20_000) { seenBefore.value >= 0 }
                onNode(hasTestTag(ProfilesTags.AVATAR_CHANGE)).performScrollTo().performClick()
                // With the app's image renderer bound (stapel-image-codec, mounted for the chat) the picked
                // picture opens the crop first: the editor's Done, then "Set as avatar".
                waitUntil(timeoutMillis = 20_000) { onAllNodes(hasTestTag(ImageEditorTags.DONE)).fetchSemanticsNodes().isNotEmpty() }
                onNode(hasTestTag(ImageEditorTags.DONE)).performClick()
                waitUntil(timeoutMillis = 20_000) { onAllNodes(hasTestTag(ImageConfirmTags.PRIMARY)).fetchSemanticsNodes().isNotEmpty() }
                onNode(hasTestTag(ImageConfirmTags.PRIMARY)).performClick()
                waitUntil(timeoutMillis = 30_000) { avatarSeen.value || onAllNodes(hasTestTag(ProfilesTags.ERROR)).fetchSemanticsNodes().isNotEmpty() }
                if (!avatarSeen.value) fail("the avatar change ended in an error on screen instead of a stored, decoded avatar")
                waitUntil(timeoutMillis = 20_000) { onAllNodes(hasTestTag(ProfilesTags.AVATAR_CHANGE) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                assertTrue(onAllNodes(hasTestTag(ProfilesTags.ERROR)).fetchSemanticsNodes().isEmpty(), "no error after the avatar change")

                // The settings avatar is drawn through the app's image loader (stapel-image-compose): the stand
                // saw the picture fetched from the app's host with the session's bearer, and it is in memory.
                val ref = checkNotNull(lastAvatarRef.value) { "no avatar reference" }
                val fetched = MutableStateFlow(false)
                watcher.launch {
                    HttpClient().use { http ->
                        while (!fetched.value) {
                            val seen = mediaSeen(http).drop(seenBefore.value)
                            fetched.value = seen.any { it.getValue("path").jsonPrimitive.content.startsWith("/$ref/") && it.getValue("authorized").jsonPrimitive.boolean }
                            if (!fetched.value) delay(200)
                        }
                    }
                }
                waitUntil(timeoutMillis = 20_000) { fetched.value }
                val images = app.koin.get<ImageLoader>()
                waitUntil(timeoutMillis = 20_000) { (images.memoryCache?.size ?: 0L) > 0L }

                // Sign-out: the session-end hook empties the loader's caches.
                watcher.launch { app.koin.get<StapelAuth>().session.logout() }
                waitUntil(timeoutMillis = 20_000) { images.memoryCache?.size == 0L }
            } finally {
                watcher.cancel()
            }
        } finally {
            app.close()
        }
    }

    /** What the stand's media route has served so far (`stand/e2e_urls.py`): path and whether a bearer came with it. */
    private suspend fun mediaSeen(http: HttpClient) =
        Json.parseToJsonElement(http.get(PROFILES_WALK_BASE_URL.trimEnd('/') + "/e2e/media/seen/").bodyAsText())
            .jsonObject.getValue("seen").jsonArray.map { it.jsonObject }

    private companion object {
        /** A 16 x 16 RGB PNG (the CDN decodes and resizes it). */
        const val PICTURE: String =
            "iVBORw0KGgoAAAANSUhEUgAAABAAAAAQCAIAAACQkWg2AAABlklEQVR4nBXRURVEIQhFUSMYgQhGMAIRiGCEE8EIRiACEYhABCLMG7/ZrMt1jMEcyGAN9kAHNjgDBnfwBj6IQQ5q0IMxJnMikzXZE53Y5EyY3Mmb+CQmOalJzw8IUxBhCVtQwYQjIFzhCS6EkEIJLR9YzIUs1mIvdGGLs2BxF2/hi1jkoha9PrCZG9mszd7oxjZnw+Zu3sY3sclNbXp/QJmKKEvZiiqmHAXlKk9xJZRUSmn9gDENMZaxDTXMOAbGNZ7hRhhplNH2gcM8yGEd9kEPdjgHDvfwDn6IQx7q0OcD/wK/Sr4jv9hfkG/1N/x/Fx44BCQU9Pc94zIvclmXfdGLXc79j9/Lu/glLnmpS98PPOZDHuuxH/qwx3n/5ffxHv6IRz7q0e8DznTEWc521DHn+D/KdZ7jTjjplNP+gWAGEqxgBxpYcOIf/AYv8CCCDCro+EAyE0lWshNNLDn5P/MmL/Ekkkwq6fxAMQspVrELLaw49S/lFq/wIoosquj6QDMbaVazG22sOf2v8Dav8SaabKrp5geIAnAQEbP2+wAAAABJRU5ErkJggg=="
    }
}

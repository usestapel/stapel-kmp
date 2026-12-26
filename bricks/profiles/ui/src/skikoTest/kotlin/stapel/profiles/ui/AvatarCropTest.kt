package stapel.profiles.ui

import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.clickable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.io.Buffer
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import stapel.image.editor.ImageConfirmTags
import stapel.image.editor.ImageEditorTags
import stapel.wire.CallAccount
import stapel.wire.FilePart
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val PICK = "test.pick"

private fun photo(): FilePart = FilePart("me.jpg", "image/jpeg", 3) { Buffer().apply { write(byteArrayOf(1, 2, 3)) } }

private fun FilePart.bytes(): ByteArray = open().buffered().use { it.readByteArray() }

/** The avatar change: crop first when the app can edit pictures, as today otherwise. */
@OptIn(ExperimentalTestApi::class)
class AvatarCropTest {
    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.click(tag: String) {
        waitUntil(timeoutMillis = 5_000) { exists(tag) }
        onNode(hasTestTag(tag), useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
    }

    private fun ComposeUiTest.change(renderer: FakeRenderer?, uploads: MutableList<FilePart>) = harness {
        AvatarChange({ photo() }, renderer, { null }, { file, _ -> uploads += file }) { onPick ->
            BasicText("pick", Modifier.testTag(PICK).clickable(enabled = onPick != null) { onPick?.invoke() })
        }
    }

    @Test
    fun withoutAnAvatarPickerTheAppsImagePickerIsUsedAndWithNeitherNothingIsOffered() = runComposeUiTest {
        val uploads = mutableListOf<FilePart>()
        var offered: Boolean? = null
        val appPicker = object : stapel.ui.StapelImagePicker {
            var max = 0
            override val available: Boolean get() = true

            @androidx.compose.runtime.Composable
            override fun rememberLauncher(max: Int, onPicked: (List<stapel.ui.PickedImage>) -> Unit): () -> Unit = {
                this.max = max
                val p = photo()
                onPicked(listOf(stapel.ui.PickedImage(stapel.image.ImageSource(p.fileName, p.contentType, p.size, p.open))))
            }
        }
        var picker: stapel.ui.StapelImagePicker by androidx.compose.runtime.mutableStateOf(stapel.ui.StapelImagePicker.None)
        harness {
            androidx.compose.runtime.CompositionLocalProvider(stapel.ui.LocalStapelImagePicker provides picker) {
                AvatarChange(null, null, { null }, { file, _ -> uploads += file }) { onPick ->
                    offered = onPick != null
                    BasicText("pick", Modifier.testTag(PICK).clickable(enabled = onPick != null) { onPick?.invoke() })
                }
            }
        }
        waitForIdle()
        assertEquals(false, offered, "no picker of either kind: no avatar change")
        picker = appPicker
        waitForIdle()
        assertEquals(true, offered)
        click(PICK)
        waitUntil(timeoutMillis = 5_000) { uploads.isNotEmpty() }
        assertEquals(1, appPicker.max, "one picture")
        assertEquals(listOf<Byte>(1, 2, 3), uploads.single().bytes().toList())
    }

    /** Another account signs in while the picture is being cropped: it stays the picture of who picked it. */
    @Test
    fun aCroppedPictureIsItsPickersWhoeverIsSignedInWhenItIsConfirmed() = runComposeUiTest {
        var signedIn = "a"
        val whose = mutableListOf<String?>()
        harness {
            AvatarChange({ photo() }, FakeRenderer(), { CallAccount(signedIn) }, { _, account -> whose += account?.id }) { onPick ->
                BasicText("pick", Modifier.testTag(PICK).clickable(enabled = onPick != null) { onPick?.invoke() })
            }
        }
        click(PICK)
        waitUntil(timeoutMillis = 5_000) { exists(ImageEditorTags.DONE) }
        signedIn = "b"
        click(ImageEditorTags.DONE)
        click(ImageConfirmTags.PRIMARY)
        waitUntil(timeoutMillis = 5_000) { whose.isNotEmpty() }
        assertEquals(listOf<String?>("a"), whose)
    }

    @Test
    fun withoutARendererThePickIsUploadedAsItWas() = runComposeUiTest {
        val uploads = mutableListOf<FilePart>()
        change(null, uploads)
        click(PICK)
        waitUntil(timeoutMillis = 5_000) { uploads.isNotEmpty() }
        assertFalse(exists(ProfilesTestTags.AVATAR_CROP), "no renderer: no crop")
        assertEquals(listOf<Byte>(1, 2, 3), uploads.single().bytes().toList())
    }

    @Test
    fun thePickIsCroppedSquareThenTheCroppedBytesAreUploaded() = runComposeUiTest {
        val uploads = mutableListOf<FilePart>()
        val renderer = FakeRenderer()
        change(renderer, uploads)
        click(PICK)
        waitUntil(timeoutMillis = 5_000) { exists(ImageEditorTags.DONE) }
        assertTrue(exists(ProfilesTestTags.AVATAR_CROP))
        assertTrue(uploads.isEmpty(), "nothing goes before the crop")
        click(ImageEditorTags.DONE)
        click(ImageConfirmTags.PRIMARY)
        waitUntil(timeoutMillis = 5_000) { uploads.isNotEmpty() }
        val (source, edit) = renderer.rendered.single()
        assertEquals("me.jpg", source, "the export starts from the picked file")
        val crop = assertNotNull(edit.crop, "a 400 × 300 picture is cut to a square")
        assertEquals(crop.width, crop.height)
        assertEquals("cropped:300x300", uploads.single().bytes().decodeToString(), "the cropped export is what uploads")
        assertFalse(exists(ProfilesTestTags.AVATAR_CROP))
    }

    @Test
    fun cancellingTheCropUploadsNothing() = runComposeUiTest {
        val uploads = mutableListOf<FilePart>()
        val renderer = FakeRenderer()
        change(renderer, uploads)
        click(PICK)
        click(ImageEditorTags.CANCEL)
        click(ImageConfirmTags.BACK)
        waitForIdle()
        assertFalse(exists(ProfilesTestTags.AVATAR_CROP))
        assertTrue(uploads.isEmpty())
        assertTrue(renderer.rendered.isEmpty())
    }

    @Test
    fun aFileThisDeviceCannotDecodeIsUploadedAsItWas() = runComposeUiTest {
        val uploads = mutableListOf<FilePart>()
        change(FakeRenderer(decodable = false), uploads)
        click(PICK)
        waitUntil(timeoutMillis = 5_000) { uploads.isNotEmpty() }
        assertEquals(listOf<Byte>(1, 2, 3), uploads.single().bytes().toList())
    }
}

package stapel.camera

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CameraCopyTest {
    @Test
    fun everyKeyHasEnglishAndRussian() {
        assertEquals(CAMERA_EN_KEYS, CAMERA_RU_KEYS)
    }

    @Test
    fun everyFailureHasATitleAndAnExplanation() {
        for (reason in CaptureFailure.entries) {
            assertTrue(CameraStrings.failureTitle(reason).key in CAMERA_EN_KEYS, "title of $reason")
            assertTrue(CameraStrings.failureText(reason).key in CAMERA_EN_KEYS, "text of $reason")
        }
    }

    @Test
    fun everyEventIsDeclaredOnce() {
        assertEquals(CameraEvents.events.size, CameraEvents.registry.size)
        assertTrue(CameraEvents.registry.all { it.startsWith("camera.") })
    }
}

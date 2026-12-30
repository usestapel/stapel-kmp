package stapel.audio.platform

import stapel.audio.MicPermission
import stapel.permissions.PermissionStatus
import kotlin.test.Test
import kotlin.test.assertEquals

class MicPermissionTest {
    @Test
    fun aStatusTheSystemDidNotGiveIsNoRefusal() {
        assertEquals(MicPermission.CanAsk, PermissionStatus.Unknown.toMic())
    }
}

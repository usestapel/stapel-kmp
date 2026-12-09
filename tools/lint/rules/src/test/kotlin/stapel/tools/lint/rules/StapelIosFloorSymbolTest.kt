package stapel.tools.lint.rules

import stapel.tools.lint.config
import stapel.tools.lint.lintAt
import stapel.tools.lint.subjects
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StapelIosFloorSymbolTest {
    private val rule get() = StapelIosFloorSymbol(config())
    private val ios = "/repo/substrate/stapel-audio-platform/src/iosMain/kotlin/stapel/audio/A.kt"

    @Test
    fun `reports post-floor classes and constants in iOS source sets, behind a version check too`() {
        val findings = rule.lintAt(
            """
            import platform.AVFAudio.AVAudioApplication
            fun a() {
                if (NSProcessInfo.processInfo.isOperatingSystemAtLeastVersion(v)) {
                    AVAudioApplication.sharedInstance()
                }
                val url = UIApplicationOpenNotificationSettingsURLString
            }
            """,
            ios,
        )
        assertEquals(listOf("AVAudioApplication", "AVAudioApplication", "UIApplicationOpenNotificationSettingsURLString"), subjects(findings))
    }

    @Test
    fun `floor-era API passes, the denylist is data`() {
        assertEquals(emptyList(), rule.lintAt("fun a() { AVAudioSession.sharedInstance() }", ios))
        val extended = StapelIosFloorSymbol(config("symbols" to listOf("AVAudioSession=99.0")))
        assertEquals(1, extended.lintAt("fun a() { AVAudioSession.sharedInstance() }", ios).size)
    }

    @Test
    fun `non-iOS source sets pass unless they import platform`() {
        val code = "fun a() = AVAudioApplication"
        assertTrue(rule.lintAt(code, "/repo/x/src/androidMain/kotlin/A.kt").isEmpty())
        assertEquals(1, rule.lintAt(code, "/repo/x/src/appleMain/kotlin/A.kt").size)
        assertEquals(1, rule.lintAt("import platform.UIKit.UIView\n$code", "/repo/x/src/fooMain/kotlin/A.kt").size)
    }
}

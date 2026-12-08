package stapel.permissions

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant

class StateCodecTest {
    private val voice = PermissionScenario("chat.voice", PermissionKind.Microphone, ScenarioPurpose.Essential)
    private val nudge = PermissionScenario("notify.message_sent", PermissionKind.Notifications, ScenarioPurpose.Opportunistic)

    @Test
    fun aStateSurvivesItsTextForm() {
        val state = PermissionPromptState()
            .with(voice, ScenarioRecord(lastShown = mapOf(PromptStep.Ask to Instant.fromEpochMilliseconds(1_000)), asks = 1))
            .with(
                nudge,
                ScenarioRecord(
                    lastShown = mapOf(PromptStep.DeniedSoft to Instant.fromEpochMilliseconds(2_000), PromptStep.DeniedDestructive to Instant.fromEpochMilliseconds(3_000)),
                    deniedShown = 2,
                    never = true,
                ),
            )
            .withAnswer(PermissionKind.Microphone, SystemAnswer.Final)
            .withAnswer(PermissionKind.Camera, SystemAnswer.MayAskAgain)
        assertEquals(state, PermissionPromptState.decode(state.encode()))
        assertEquals(state.encode(), PermissionPromptState.decode(state.encode()).encode(), "stable text")
    }

    @Test
    fun unreadableTextIsAnEmptyStateNeverAnException() {
        assertEquals(PermissionPromptState(), PermissionPromptState.decode(null))
        assertEquals(PermissionPromptState(), PermissionPromptState.decode("another format\na x final"))
        val damaged = PermissionPromptState.decode("stapel.permissions 1\na camera final\ns chat.voice ask=oops asks=-3 never=1\nzz\na Bad final")
        assertEquals(mapOf("camera" to SystemAnswer.Final), damaged.answers)
        assertEquals(ScenarioRecord(never = true), damaged.scenarios["chat.voice"])
    }

    @Test
    fun idsAreValidated() {
        assertFailsWith<IllegalArgumentException> { PermissionKind("Camera") }
        assertFailsWith<IllegalArgumentException> { PermissionScenario("has space", PermissionKind.Camera, ScenarioPurpose.Essential) }
        assertFailsWith<IllegalArgumentException> { PermissionScenario("s", PermissionKind.Camera, ScenarioPurpose.Essential, maxAsks = 0) }
        assertEquals(PermissionKind("camera"), PermissionKind.Camera)
        assertEquals<PermissionKind>(PermissionKind("camera"), object : PermissionKind("camera") {}, "a subclass is equal by id")
    }

    @Test
    fun defaultKeysFollowTheKindAndStep() {
        val keys = PromptTexts.forKind(PermissionKind.LocationWhenInUse)
        assertEquals("stapel.permissions.location.when_in_use.ask.title", keys.ask.title)
        assertEquals("stapel.permissions.location.when_in_use.denied_destructive.secondary", keys.of(PromptStep.DeniedDestructive).secondary)
    }
}

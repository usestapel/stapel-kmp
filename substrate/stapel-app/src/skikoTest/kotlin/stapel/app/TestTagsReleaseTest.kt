package stapel.app

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.serialization.Serializable
import stapel.app.di.ANALYTICS_NOT_ARMED_TAG
import stapel.app.di.BrickContext
import stapel.app.di.StapelAppContent
import stapel.app.di.TEST_TAGS_ON_TAG
import stapel.app.di.stapelApp
import stapel.config.Posture
import stapel.config.StapelEnvironment
import stapel.navigation.NavIcons
import stapel.navigation.PathCodec
import stapel.navigation.Route
import stapel.navigation.compose.navContribution
import stapel.runtime.EventCatalog
import stapel.runtime.Mark
import stapel.runtime.PlatformContext
import stapel.runtime.StapelEvent
import stapel.testing.RecordingLogger
import stapel.testing.testEnvironment
import stapel.ui.StapelButton
import stapel.ui.StapelText
import stapel.ui.interaction.interactionTag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Serializable
private data object ProofRoute : Route

private object ProofEvents : EventCatalog("proof") {
    val Saved: StapelEvent = event("proof.order.saved", "The order was saved")
    val Total: Mark = mark("proof.order.total", "The order total")
}

/**
 * The release proof: an environment that does not ask for test tags (any posture, the flag missing) renders
 * no node with a test tag and never logs `stapel.ui TEST TAGS ON`; one that sets `testTags = true` tags the
 * same screen and logs the marker once. Also: with no analytics bound, the app says so once.
 */
@OptIn(ExperimentalTestApi::class)
class TestTagsReleaseTest {
    private val tagged = SemanticsMatcher.keyIsDefined(SemanticsProperties.TestTag)

    private fun proofApp(posture: Posture, logger: RecordingLogger, testTags: Boolean? = null) = stapelApp(PlatformContext()) {
        val base = if (posture == Posture.Live) "https://api.test/" else "http://127.0.0.1:8000/"
        val env = testEnvironment(baseUrl = base, posture = posture)
        // The environment as a build gets it: the flag only when the environment sets it.
        environment(
            if (testTags == null) {
                StapelEnvironment(env.name, env.posture, defaultEndpoint = env.defaultEndpoint, client = env.client)
            } else {
                StapelEnvironment.single(env.name, base, posture, env.client, testTags = testTags)
            },
        )
        logger(logger)
        screens({ _: BrickContext ->
            navContribution("app:proof", "0") {
                destination<ProofRoute>(
                    id = "proof.order", path = "/order", labelKey = "proof.order", icon = NavIcons.Home,
                    codec = PathCodec.constant(ProofRoute), requiresAuth = false, order = 0,
                ) {
                    Column {
                        StapelText("12.00", Modifier.interactionTag(ProofEvents.Total))
                        StapelButton("Save", {}, event = ProofEvents.Saved)
                    }
                }
            }
        })
        withoutSessions()
        global(false)
    }

    private suspend fun androidx.compose.ui.test.ComposeUiTest.assertUntagged(posture: Posture) {
        val logger = RecordingLogger()
        proofApp(posture, logger).use { app ->
            assertEquals(false, app.testTags, "a missing flag is off under $posture")
            setContent { StapelAppContent(app) }
            awaitUntil(10_000) { onAllNodes(hasText("Save")).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(0, onAllNodes(tagged, useUnmergedTree = true).fetchSemanticsNodes().size, "a build without the flag carries no test tag")
            awaitUntil(5_000) { logger.contains("stapel.analytics NOT ARMED") }
            assertEquals(1, logger.records.count { it.tag == ANALYTICS_NOT_ARMED_TAG && it.message == "stapel.analytics NOT ARMED" })
            assertEquals(0, logger.records.count { it.message == "stapel.ui TEST TAGS ON" }, "a release smoke asserts this line is absent")
        }
    }

    @Test
    fun aLiveAppWithoutTheFlagRendersNoTaggedNode() = runComposeUiTest { assertUntagged(Posture.Live) }

    @Test
    fun aPrototypeAppWithoutTheFlagRendersNoTaggedNodeEither() = runComposeUiTest { assertUntagged(Posture.Prototype) }

    @Test
    fun anEnvironmentThatSetsTheFlagTagsTheSameScreenAndSaysSo() = runComposeUiTest {
        val logger = RecordingLogger()
        proofApp(Posture.Live, logger, testTags = true).use { app ->
            assertEquals(true, app.testTags)
            setContent { StapelAppContent(app) }
            awaitUntil(10_000) { onAllNodes(hasText("Save")).fetchSemanticsNodes().isNotEmpty() }
            val tags = onAllNodes(tagged, useUnmergedTree = true).fetchSemanticsNodes().map { it.config[SemanticsProperties.TestTag] }
            assertTrue("proof.order.saved" in tags && "proof.order.total" in tags, "$tags")
            awaitUntil(5_000) { logger.contains("stapel.ui TEST TAGS ON") }
            assertEquals(1, logger.records.count { it.tag == TEST_TAGS_ON_TAG && it.message == "stapel.ui TEST TAGS ON" })
        }
    }
}

package stapel.permissions

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * Every cell of the decision table: purpose × status × stored record. The table is written out, not
 * derived, so a changed rule turns exactly its cells red.
 */
class DecisionTableTest {
    private val now = Instant.fromEpochMilliseconds(1_800_000_000_000)
    private fun ago(d: Duration) = now - d

    private val records: Map<String, ScenarioRecord> = mapOf(
        "fresh" to ScenarioRecord(),
        "askRecent" to ScenarioRecord(lastShown = mapOf(PromptStep.Ask to ago(1.hours)), asks = 1),
        "askOld" to ScenarioRecord(lastShown = mapOf(PromptStep.Ask to ago(25.hours)), asks = 1),
        "softRecent" to ScenarioRecord(
            lastShown = mapOf(PromptStep.Ask to ago(30.hours), PromptStep.DeniedSoft to ago(1.hours)), asks = 1, deniedShown = 1,
        ),
        "softOld" to ScenarioRecord(
            lastShown = mapOf(PromptStep.Ask to ago(50.hours), PromptStep.DeniedSoft to ago(25.hours)), asks = 1, deniedShown = 1,
        ),
        "never" to ScenarioRecord(
            lastShown = mapOf(PromptStep.DeniedDestructive to ago(50.hours)), asks = 1, deniedShown = 2, never = true,
        ),
        "capped" to ScenarioRecord(lastShown = mapOf(PromptStep.Ask to ago(50.hours)), asks = 3),
    )

    private val statuses: Map<String, PermissionStatus> = mapOf(
        "granted" to PermissionStatus.Granted(),
        "grantedLimited" to PermissionStatus.Granted(setOf(GrantLimit.LimitedSelection)),
        "unsupported" to PermissionStatus.Unsupported(UnsupportedReason.NotNeeded),
        "canAsk" to PermissionStatus.CanAsk,
        "denied" to PermissionStatus.Denied,
        "restricted" to PermissionStatus.Restricted,
        "misconfigured" to PermissionStatus.Misconfigured(listOf("NSCameraUsageDescription")),
        "unknown" to PermissionStatus.Unknown,
    )

    private fun scenario(purpose: ScenarioPurpose) = PermissionScenario("s", PermissionKind.Camera, purpose, maxAsks = 3)

    private val show = { step: PromptStep -> PermissionDecision.Show(step) }
    private val proceed = PermissionDecision.Proceed
    private fun cooldown(step: PromptStep, left: Duration) = PermissionDecision.Suppressed(SuppressReason.Cooldown(step, now + left))
    private val never = PermissionDecision.Suppressed(SuppressReason.Never)
    private val capped = PermissionDecision.Suppressed(SuppressReason.MaxAsks)
    private val restricted = PermissionDecision.Suppressed(SuppressReason.Restricted)
    private val misconfigured = PermissionDecision.Suppressed(SuppressReason.Misconfigured(listOf("NSCameraUsageDescription")))

    private val noAnswer = PermissionDecision.Suppressed(SuppressReason.NoAnswer)

    /** Rows: status; columns: record, in the order of [records]. */
    private val essential: Map<String, List<PermissionDecision>> = mapOf(
        "granted" to List(7) { proceed },
        "grantedLimited" to List(7) { proceed },
        "unsupported" to List(7) { proceed },
        "canAsk" to List(7) { show(PromptStep.Ask) },
        "denied" to List(7) { show(PromptStep.DeniedSoft) },
        "restricted" to List(7) { restricted },
        "misconfigured" to List(7) { misconfigured },
        "unknown" to List(7) { noAnswer },
    )

    private val opportunistic: Map<String, List<PermissionDecision>> = mapOf(
        "granted" to List(7) { proceed },
        "grantedLimited" to List(7) { proceed },
        "unsupported" to List(7) { proceed },
        //                fresh                 askRecent                         askOld                softRecent            softOld               never  capped
        "canAsk" to listOf(show(PromptStep.Ask), cooldown(PromptStep.Ask, 23.hours), show(PromptStep.Ask), show(PromptStep.Ask), show(PromptStep.Ask), never, capped),
        "denied" to listOf(
            show(PromptStep.DeniedSoft), show(PromptStep.DeniedSoft), show(PromptStep.DeniedSoft),
            cooldown(PromptStep.DeniedDestructive, 23.hours), show(PromptStep.DeniedDestructive), never, show(PromptStep.DeniedSoft),
        ),
        "restricted" to List(7) { restricted },
        "misconfigured" to List(7) { misconfigured },
        "unknown" to List(7) { noAnswer },
    )

    @Test
    fun everyCellOfTheTable() {
        var cells = 0
        for ((purpose, table) in listOf(ScenarioPurpose.Essential to essential, ScenarioPurpose.Opportunistic to opportunistic)) {
            assertEquals(statuses.keys, table.keys, "every status has a row")
            for ((statusName, row) in table) {
                assertEquals(records.size, row.size, "every record has a column ($purpose, $statusName)")
                records.values.zip(row).forEachIndexed { i, (record, expected) ->
                    val actual = decide(scenario(purpose), statuses.getValue(statusName), record, now)
                    assertEquals(expected, actual, "$purpose × $statusName × ${records.keys.elementAt(i)}")
                    cells++
                }
            }
        }
        assertEquals(2 * 8 * 7, cells)
    }

    @Test
    fun aRefusalInTheSameRequestSkipsTheRefusalStepsCooldownButNotNever() {
        val opp = scenario(ScenarioPurpose.Opportunistic)
        assertEquals(show(PromptStep.DeniedDestructive), decide(opp, PermissionStatus.Denied, records.getValue("softRecent"), now, afterRefusal = true))
        assertEquals(never, decide(opp, PermissionStatus.Denied, records.getValue("never"), now, afterRefusal = true))
    }

    @Test
    fun withoutAnExplanationOrForProvisionalNotificationsTheSystemIsAskedDirectly() {
        val bare = PermissionScenario("bare", PermissionKind.Microphone, ScenarioPurpose.Essential, explain = false)
        assertEquals(PermissionDecision.AskSystem, decide(bare, PermissionStatus.CanAsk, ScenarioRecord(), now))
        assertEquals(show(PromptStep.DeniedSoft), decide(bare, PermissionStatus.Denied, ScenarioRecord(), now), "refusal steps are still shown")
        val quiet = PermissionScenario("quiet", PermissionKind.NotificationsProvisional, ScenarioPurpose.Opportunistic)
        assertEquals(PermissionDecision.AskSystem, decide(quiet, PermissionStatus.CanAsk, ScenarioRecord(), now))
        val recent = ScenarioRecord(lastShown = mapOf(PromptStep.Ask to ago(1.hours)), asks = 1)
        assertEquals(cooldown(PromptStep.Ask, 23.hours), decide(quiet, PermissionStatus.CanAsk, recent, now), "a direct ask still has its cooldown")
    }

    @Test
    fun cooldownsArePerScenarioOverridable() {
        val short = PermissionScenario("short", PermissionKind.Camera, ScenarioPurpose.Opportunistic, cooldowns = PromptCooldowns(ask = 30.minutes))
        assertEquals(show(PromptStep.Ask), decide(short, PermissionStatus.CanAsk, records.getValue("askRecent"), now))
    }

    @Test
    fun aGrantFromOutsideEndsTheRefusalEvolution() {
        val reset = reconcile(records.getValue("never"), PermissionStatus.Granted())
        assertEquals(0, reset.deniedShown)
        assertEquals(false, reset.never)
        assertEquals(null, reset.lastDeniedShown)
        assertEquals(1, reset.asks, "ask counts are kept")
        val opp = scenario(ScenarioPurpose.Opportunistic)
        assertEquals(show(PromptStep.DeniedSoft), decide(opp, PermissionStatus.Denied, reset, now), "revoked again: soft first")
        assertEquals(records.getValue("never"), reconcile(records.getValue("never"), PermissionStatus.Denied), "a refusal keeps the evolution")
        assertEquals(records.getValue("softOld"), reconcile(records.getValue("softOld"), PermissionStatus.CanAsk))
    }
}

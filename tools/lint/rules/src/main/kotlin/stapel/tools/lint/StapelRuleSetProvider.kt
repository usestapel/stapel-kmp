package stapel.tools.lint

import dev.detekt.api.RuleName
import dev.detekt.api.RuleSet
import dev.detekt.api.RuleSetId
import dev.detekt.api.RuleSetProvider
import stapel.tools.lint.rules.StapelCredentialHeader
import stapel.tools.lint.rules.StapelDirectSkinSlot
import stapel.tools.lint.rules.StapelHardcodedText
import stapel.tools.lint.rules.StapelIosFloorSymbol
import stapel.tools.lint.rules.StapelMixedScriptWord
import stapel.tools.lint.rules.StapelNonEnglishSource
import stapel.tools.lint.rules.StapelPermissionKindLiteral
import stapel.tools.lint.rules.StapelRawColor
import stapel.tools.lint.rules.StapelRawDirectory
import stapel.tools.lint.rules.StapelRawNetwork
import stapel.tools.lint.rules.StapelRawSocket
import stapel.tools.lint.rules.StapelRawStorage
import stapel.tools.lint.rules.StapelSessionFallback
import stapel.tools.lint.rules.StapelSuppressionReason
import stapel.tools.lint.rules.StapelUntrackedInteraction

/** The `stapel` rule set: every Stapel rule, loaded by detekt through the service file. */
public class StapelRuleSetProvider : RuleSetProvider {
    /** `stapel`: the key of the rule set's block in a detekt configuration. */
    override val ruleSetId: RuleSetId = RuleSetId(ID)

    /** Every Stapel rule by name. */
    override fun instance(): RuleSet = RuleSet(
        ruleSetId,
        mapOf(
            RuleName("StapelRawColor") to ::StapelRawColor,
            RuleName("StapelHardcodedText") to ::StapelHardcodedText,
            RuleName("StapelUntrackedInteraction") to ::StapelUntrackedInteraction,
            RuleName("StapelNonEnglishSource") to ::StapelNonEnglishSource,
            RuleName("StapelMixedScriptWord") to ::StapelMixedScriptWord,
            RuleName("StapelPermissionKindLiteral") to ::StapelPermissionKindLiteral,
            RuleName("StapelIosFloorSymbol") to ::StapelIosFloorSymbol,
            RuleName("StapelSessionFallback") to ::StapelSessionFallback,
            RuleName("StapelRawNetwork") to ::StapelRawNetwork,
            RuleName("StapelRawStorage") to ::StapelRawStorage,
            RuleName("StapelRawDirectory") to ::StapelRawDirectory,
            RuleName("StapelRawSocket") to ::StapelRawSocket,
            RuleName("StapelCredentialHeader") to ::StapelCredentialHeader,
            RuleName("StapelSuppressionReason") to ::StapelSuppressionReason,
            RuleName("StapelDirectSkinSlot") to ::StapelDirectSkinSlot,
        ),
    )


    /** Holds the rule set id. */
    public companion object {
        /** The rule set id (`stapel:` in a detekt configuration). */
        public const val ID: String = "stapel"
    }
}

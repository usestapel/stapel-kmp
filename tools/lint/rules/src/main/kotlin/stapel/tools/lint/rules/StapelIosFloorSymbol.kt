package stapel.tools.lint.rules

import dev.detekt.api.Config
import dev.detekt.api.config
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import stapel.tools.lint.StapelRule
import stapel.tools.lint.keyValues
import stapel.tools.lint.sourceSetOf

/**
 * `StapelIosFloorSymbol`: iOS code never names an Objective-C class or a strongly linked constant
 * introduced after the iOS floor (15.0). Kotlin/Native binds every referenced class
 * (`_OBJC_CLASS_$_<Class>`) and global constant as a strong symbol, so the app stops in the dynamic
 * linker on an older iOS even when every use sits behind an OS version check (docs/gates.md, "The iOS
 * floor"). Methods are fine behind a check; classes and constants are not — reach them from the app
 * shell's Swift under `#available` or by name at run time (`NSClassFromString`).
 *
 * The denylist is data (`symbols`, `Name=iOS version`), starting from the symbols this repository
 * documents; extend it per Xcode update. Applies to source sets compiled for iOS (`iosSourceSets`
 * globs over the source-set name) and to any file importing `platform.*`.
 */
public class StapelIosFloorSymbol(config: Config) : StapelRule(
    config,
    "An iOS source set names a class or constant introduced after the iOS floor.",
) {
    private val floor: String by config("15.0")
    private val iosSourceSets: List<String> by config(listOf("ios*", "apple*", "darwin*", "native*"))
    private val symbols: List<String> by config(
        listOf(
            "AVAudioApplication=17.0",
            "UIApplicationOpenNotificationSettingsURLString=16.0",
            "UICalendarView=16.0",
            "UIEditMenuInteraction=16.0",
            "UIFindInteraction=16.0",
            "UIPasteControl=16.0",
            "UIContentUnavailableConfiguration=17.0",
            "UIHoverStyle=17.0",
        ),
    )

    private val denied: Map<String, String> by lazy { keyValues(symbols) }
    private val sourceSetGlobs: List<Regex> by lazy { iosSourceSets.map { Regex(it.replace("*", ".*")) } }
    private var applies = false

    /** detekt visitor: checks every file. */
    override fun visitKtFile(file: KtFile) {
        val set = sourceSetOf(path)
        applies = (set != null && sourceSetGlobs.any { it.matches(set) }) ||
            file.importDirectives.any { it.importedFqName?.asString()?.startsWith("platform.") == true }
        if (applies) super.visitKtFile(file)
    }

    /** detekt visitor: checks every import directive. */
    override fun visitImportDirective(importDirective: KtImportDirective) {
        super.visitImportDirective(importDirective)
        val name = importDirective.importedFqName?.shortName()?.asString() ?: return
        denied[name]?.let { flag(importDirective, name, it) }
    }

    /** detekt visitor: checks every reference expression. */
    override fun visitReferenceExpression(expression: org.jetbrains.kotlin.psi.KtReferenceExpression) {
        super.visitReferenceExpression(expression)
        if (expression !is KtNameReferenceExpression) return
        if (expression.parents().any { it is KtImportDirective }) return
        val name = expression.getReferencedName()
        denied[name]?.let { flag(expression, name, it) }
    }

    private fun flag(at: com.intellij.psi.PsiElement, name: String, since: String) {
        report(
            at,
            name,
            "is iOS $since API, above the floor ($floor). Kotlin/Native links it strongly, so the app does not " +
                "launch on iOS $floor even behind a version check. Reach it from the app shell's Swift under " +
                "#available, or by name at run time (NSClassFromString) with a floor-era fallback.",
        )
    }

    private fun com.intellij.psi.PsiElement.parents(): Sequence<com.intellij.psi.PsiElement> =
        generateSequence(parent) { it.parent }
}

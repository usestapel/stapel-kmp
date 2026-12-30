package stapel.conventions

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

private const val NAME = """`[^`\n]+`|\w+"""
private val PACKAGE = Regex("""^\s*package\s+([\w.]+)""", RegexOption.MULTILINE)
private val IMPORT = Regex("""^\s*import\s+([\w.]+)\.(\w+|\*)\s*$""", RegexOption.MULTILINE)
private val FUN = Regex("""\bfun\s+(?:<[^(]*>\s*)?(?:[\w.<>?]+\.)?($NAME)\s*(?=\()""")

/** The calls that start a test run. In the browser each returns a promise, and only a returned one is waited for. */
private val RUNNER = Regex("""(?<![\w`])(?:runTest|runComposeUiTest|runSkikoComposeUiTest)\s*(?=[({])""")

/** What may stand before a returned runner, arguments left out: nothing, `kotlinx.coroutines.test.`, `TestScope().`. */
private val RECEIVER = Regex("""\s*(?:\w+\s*\.\s*)*""")
private val RETURN = Regex("""\breturn\b(?=[ \t])""")

/** An unqualified call, or one on `this`: what a helper of the same class, file or package looks like. */
private val CALL = Regex("""(?<![\w.`])(?:this(?:@\w+)?\s*\.\s*)?($NAME)\s*(?:<[\w.<>?, ]*>\s*)?(?=[({])""")

private val COMPANION = Regex("""\bcompanion\s+object\b[^{}]*$""")

/** A function of one file; [scope] is the block it is declared in (null: top level) and with it who can call it by name. */
private class TestFunction(
    val file: TestFile,
    val name: String,
    val start: Int,
    val body: IntRange,
    val expression: Boolean,
    val returnsUnit: Boolean,
    val private: Boolean,
    val parameters: Boolean,
    val scope: IntRange?,
)

private class TestFile(val path: String, text: String) {
    val code = blankCommentsAndStrings(text)
    val pkg = PACKAGE.find(code)?.groupValues?.get(1).orEmpty()
    val imports = IMPORT.findAll(code).map { it.groupValues[1] to it.groupValues[2] }.toList()
    private val blocks = blocksOf(code)
    val functions = FUN.findAll(code).mapNotNull(::function).toList()

    fun line(offset: Int): Int = code.subSequence(0, offset).count { it == '\n' } + 1

    fun functionAt(offset: Int): TestFunction? = functions.filter { offset in it.body }.minByOrNull { it.body.last - it.body.first }

    private fun function(m: MatchResult): TestFunction? {
        val afterParameters = closing(code, m.range.last + 1) + 1
        val header = Regex("""\s*(?::\s*([^={]+?))?\s*([={])""").matchAt(code, afterParameters) ?: return null
        val at = header.range.last
        val expression = header.groupValues[2] == "="
        val body = if (expression) at + 1..expressionEnd(code, at + 1) else at..closing(code, at)
        val modifiers = code.substring(code.lastIndexOf('\n', m.range.first) + 1, m.range.first)
        return TestFunction(
            this, m.groupValues[1], m.range.first, body, expression, header.groupValues[1].trim() == "Unit",
            Regex("""\bprivate\b""").containsMatchIn(modifiers),
            code.substring(m.range.last + 2, afterParameters - 1).isNotBlank(),
            scopeOf(m.range.first),
        )
    }

    /** The innermost block around [offset]; a companion's members are called by name from its whole class. */
    private fun scopeOf(offset: Int): IntRange? {
        val around = blocks.filter { offset in it }.sortedBy { it.last - it.first }
        val inner = around.firstOrNull() ?: return null
        return if (COMPANION.containsMatchIn(code.substring(0, inner.first))) around.getOrNull(1) else inner
    }
}

private fun blocksOf(code: String): List<IntRange> {
    val open = ArrayDeque<Int>()
    val out = mutableListOf<IntRange>()
    code.forEachIndexed { i, c ->
        if (c == '{') open.addLast(i) else if (c == '}') open.removeLastOrNull()?.let { out += it..i }
    }
    return out
}

/** The bracket that closes the one at [open]. */
private fun closing(code: String, open: Int): Int {
    var depth = 0
    for (k in open until code.length) {
        when (code[k]) {
            '(', '{', '[' -> depth++
            ')', '}', ']' -> if (--depth == 0) return k
        }
    }
    return code.length - 1
}

/** Whether [before] is only the receiver of the run that follows it, so the run is the value of the expression. */
private fun isReceiver(before: String): Boolean {
    val names = StringBuilder()
    var k = 0
    while (k < before.length) {
        if (before[k] == '(') {
            k = closing(before, k)
            if (before[k] != ')') return false
        } else {
            names.append(before[k])
        }
        k++
    }
    return RECEIVER.matches(names)
}

private fun isReturned(before: String): Boolean = RETURN.findAll(before).lastOrNull()?.let { isReceiver(before.substring(it.range.last + 1)) } ?: false

/** Where an expression body ends: a line break outside brackets that the next line does not continue. */
private fun expressionEnd(code: String, from: Int): Int {
    var k = from
    while (k < code.length) {
        when (code[k]) {
            '(', '{', '[' -> k = closing(code, k)
            ')', '}', ']' -> return k - 1
            '\n' -> {
                val before = code.substring(from, k).trimEnd()
                val continued = before.isEmpty() || before.last() in "=,+-*/<&|:" ||
                    Regex("""\s*(\.|\?|&&|\|\||else\b)""").matchesAt(code, k)
                if (!continued) return k
            }
        }
        k++
    }
    return code.length - 1
}

/** The function an unqualified call of [name] at [offset] means: innermost block, then the file, the package, an import. */
private fun TestFile.resolve(name: String, call: IntRange, topLevel: Map<String, List<TestFunction>>): List<TestFunction> {
    // A call that passes something never means the function without parameters (a test named like the helper it calls).
    val passes = code[call.last + 1] == '{' || code.substring(call.last + 2, closing(code, call.last + 1)).isNotBlank() ||
        Regex("""\s*\{""").matchesAt(code, closing(code, call.last + 1) + 1)
    fun fits(f: TestFunction) = f.parameters || !passes
    val inner = functions.filter { f -> f.name == name && f.scope != null && call.first in f.scope && fits(f) }
    if (inner.isNotEmpty()) {
        val nearest = inner.minOf { it.scope!!.last - it.scope.first }
        return inner.filter { it.scope!!.last - it.scope.first == nearest }
    }
    val outer = topLevel[name].orEmpty().filter(::fits)
    return outer.filter { it.file === this }.ifEmpty {
        outer.filter { f -> !f.private && (f.file.pkg == pkg || imports.any { (p, n) -> p == f.file.pkg && (n == name || n == "*") }) }
    }
}

/**
 * G-T2 over the test sources one browser test run is compiled from (`path` → text): a function that starts a
 * test run, itself or through a helper, returns it, so the browser waits for it. Helpers are resolved as
 * Kotlin does it for unqualified names; `path` → findings.
 */
fun testReturnFindings(sources: Map<String, String>): Map<String, List<SourceFinding>> {
    val files = sources.map { (path, text) -> TestFile(path, text) }
    val topLevel = files.flatMap { it.functions }.filter { it.scope == null }.groupBy { it.name }
    // Every function that starts a run, with the offsets of the calls that do.
    val starts = mutableMapOf<TestFunction, MutableSet<IntRange>>()
    fun add(file: TestFile, call: IntRange): Boolean =
        file.functionAt(call.first)?.let { starts.getOrPut(it) { mutableSetOf() }.add(call) } ?: false
    files.forEach { f -> RUNNER.findAll(f.code).forEach { add(f, it.range) } }
    val calls = files.flatMap { f ->
        val declared = f.functions.map { f.code.indexOf(it.name, it.start) }.toSet()
        CALL.findAll(f.code).filter { it.range.first !in declared }
            .mapNotNull { c -> f.resolve(c.groupValues[1], c.range, topLevel).ifEmpty { null }?.let { Triple(f, c.range, it) } }
    }
    do {
        val grew = calls.count { (f, call, targets) -> targets.any { it in starts } && add(f, call) }
    } while (grew > 0)

    return starts.mapNotNull { (f, runs) ->
        val code = f.file.code
        val problem = when {
            f.returnsUnit -> "declares `: Unit`"
            f.expression && runs.size > 1 -> "starts ${runs.size} runs and can return only one"
            f.expression -> if (isReceiver(code.substring(f.body.first, runs.single().first))) null else "does not return the run itself"
            runs.any { !isReturned(code.substring(f.body.first, it.first)) } -> "drops the run it starts"
            else -> null
        }
        problem?.let { f.file.path to SourceFinding("G-T2", f.file.line(f.start), "${f.name} $it") }
    }.groupBy({ it.first }, { it.second }).mapValues { (_, hits) -> hits.sortedBy { it.line } }.toSortedMap()
}

/** `checkTestsReturnTheirRun` (G-T2): no test of the browser run is reported green before it has finished. */
@CacheableTask
abstract class CheckTestsReturnTheirRun : StapelSourceGate() {
    /** Every source file of the module's `wasmJs` test compilation. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    /** Module directory, for messages. */
    @get:Internal
    abstract val moduleDir: DirectoryProperty

    @TaskAction
    fun run() {
        val dir = moduleDir.get().asFile
        val texts = sources.files.filter { it.extension == "kt" }.associate { it.relativeTo(dir).invariantSeparatorsPath to it.readText() }
        val findings = testReturnFindings(texts)
        if (findings.isNotEmpty()) {
            throw GradleException(
                "checkTestsReturnTheirRun (${projectPath.get()}): in the browser runTest / runComposeUiTest return a promise, and a " +
                    "test that does not return it is green whatever its assertions say. Write `fun x() = runTest { … }`, for " +
                    "a helper too (no `: Unit`, no block body around it); for several cases put the loop inside the one " +
                    "run, or write one test per case; for `server.use { runTest { … } }`, `with(x) { runTest { … } }` or " +
                    "`val r = runTest { … }; return r` move the wrapper inside the run, return the run directly (docs/gates.md):\n" +
                    findings.flatMap { (path, hits) -> hits.map { "  $path:${it.line}: ${it.rule} ${it.what}" } }.joinToString("\n"),
            )
        }
        pass("ok")
    }
}

/** Registers `checkTestsReturnTheirRun` in a module that has a `wasmJs` target, whichever plugin or build file added it. */
internal fun Project.registerTestReturnCheck() {
    pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
        val targets = extensions.getByType(KotlinMultiplatformExtension::class.java).targets
        targets.matching { it.name == "wasmJs" }.configureEach {
            val tests = compilations.named("test")
            val check = tasks.register("checkTestsReturnTheirRun", CheckTestsReturnTheirRun::class.java) {
                group = STAPEL_GATES
                description = "A test that runs in the browser returns the run it starts (G-T2)."
                projectPath.set(path)
                sources.from(provider { tests.get().allKotlinSourceSets.map { it.kotlin } })
                moduleDir.set(layout.projectDirectory)
                stamp.set(layout.buildDirectory.file("stapel-gates/checkTestsReturnTheirRun"))
            }
            pluginManager.withPlugin("lifecycle-base") { tasks.named("check").configure { dependsOn(check) } }
            tasks.named("stapelCheckFast").configure { dependsOn(check) }
        }
    }
}

package stapel.tools.lint.cli

import dev.detekt.cli.CliRunner
import java.io.File
import kotlin.system.exitProcess

/**
 * The runner behind `checkStapelLint` (this repository) and `stapelLint` (an app, through
 * `io.github.usestapel.lint`): detekt in-process with only the `stapel` rule set, then the baseline
 * ratchet. Arguments:
 *
 * `--module-dir <dir> --input <dir,dir> [--config <overlay.yml>] --baseline <file> [--report <file>]
 * [--label <name>] [--update-baseline]`
 *
 * Exit status 0 when nothing is new and nothing in the baseline is stale (or after an update), 1
 * otherwise, 2 when detekt itself failed.
 */
public object StapelLint {
    /** Classpath resource holding the rule set's default configuration. */
    public const val DEFAULT_CONFIG: String = "stapel/lint/detekt.yml"

    /** Entry point. */
    @JvmStatic
    public fun main(args: Array<String>) {
        exitProcess(run(args.toList(), System.out, System.err))
    }

    /** Runs the lint; returns the exit status. */
    public fun run(args: List<String>, out: Appendable, err: Appendable): Int {
        val opts = parse(args)
        val moduleDir = File(opts.getValue("--module-dir")).absoluteFile
        val inputs = opts.getValue("--input").split(',').filter { it.isNotBlank() }.map { File(it) }.filter { it.isDirectory }
        val baselineFile = File(opts.getValue("--baseline"))
        val label = opts["--label"] ?: moduleDir.name
        val update = "--update-baseline" in opts
        val findings = if (inputs.isEmpty()) emptyList() else analyse(moduleDir, inputs, opts["--config"]?.let(::File), err) ?: return 2
        opts["--report"]?.let { File(it).apply { parentFile?.mkdirs() }.writeText(findings.joinToString("") { f -> "${f.key.file}:${f.line}: [${f.key.rule}] ${f.message}\n" }) }
        if (update) {
            if (findings.isEmpty()) baselineFile.delete() else baselineFile.writeText(Baseline.render(findings))
            out.appendLine("stapel lint $label: baseline holds ${findings.size} finding(s) -> ${baselineFile.path}")
            return 0
        }
        val verdict = Baseline.compare(findings, Baseline.read(baselineFile))
        if (verdict.green) {
            out.appendLine("stapel lint $label: ${findings.size} finding(s), all held by the baseline")
            return 0
        }
        if (verdict.new.isNotEmpty()) {
            err.appendLine("stapel lint $label: ${verdict.new.size} new finding(s):")
            verdict.new.forEach { f -> err.appendLine("  ${File(moduleDir, f.key.file).path}:${f.line}: [${f.key.rule}] ${f.message}") }
        }
        if (verdict.stale.isNotEmpty()) {
            err.appendLine("stapel lint $label: the baseline holds ${verdict.stale.values.sum()} finding(s) that no longer occur — shrink it (stapelLintBaseline):")
            verdict.stale.forEach { (k, n) -> err.appendLine("  [${k.rule}] ${k.file} `${k.subject}` x$n") }
        }
        return 1
    }

    private fun analyse(moduleDir: File, inputs: List<File>, overlay: File?, err: Appendable): List<Finding>? {
        val defaults = File.createTempFile("stapel-lint", ".yml").apply { deleteOnExit() }
        val resource = StapelLint::class.java.classLoader.getResourceAsStream(DEFAULT_CONFIG)
            ?: error("$DEFAULT_CONFIG is missing from the classpath")
        resource.use { input -> defaults.outputStream().use { input.copyTo(it) } }
        // The overlay first: detekt looks a property up in the files in the order given.
        val configs = listOfNotNull(overlay?.takeIf { it.isFile }, defaults).flatMap { listOf("--config", it.absolutePath) }
        val detektOut = StringBuilder()
        val result = CliRunner().run(
            arrayOf(
                *inputs.flatMap { listOf("--input", it.absolutePath) }.toTypedArray(),
                *configs.toTypedArray(),
                "--disable-default-rulesets",
                "--base-path", moduleDir.path,
                "--fail-on-severity", "never",
            ),
            detektOut,
            err,
        )
        result.error?.let { e ->
            err.appendLine("stapel lint: detekt failed: $e")
            generateSequence(e.cause) { it.cause }.forEach { err.appendLine("  caused by: $it") }
            err.appendLine(detektOut)
            return null
        }
        val issues = result.container?.issues.orEmpty()
        return issues.map { issue ->
            val location = issue.location
            val abs = location.path.toFile().let { if (it.isAbsolute) it else File(moduleDir, it.path) }
            val rel = abs.absoluteFile.relativeTo(moduleDir).invariantSeparatorsPath
            val rule = issue.ruleInstance.id.substringBefore('/')
            Finding(FindingKey(rule, rel, subjectOf(issue.message)), location.source.line, issue.message)
        }
    }

    /** The subject a Stapel finding message starts with (`` `subject` explanation``); the message otherwise. */
    public fun subjectOf(message: String): String =
        if (message.startsWith("`")) message.substring(1).substringBefore('`') else message.take(80)

    private fun parse(args: List<String>): Map<String, String> {
        val map = linkedMapOf<String, String>()
        var i = 0
        while (i < args.size) {
            val a = args[i]
            if (a == "--update-baseline") { map[a] = ""; i++; continue }
            require(a.startsWith("--") && i + 1 < args.size) { "stapel lint: unexpected argument '$a'" }
            map[a] = args[i + 1]
            i += 2
        }
        for (required in listOf("--module-dir", "--input", "--baseline")) require(required in map) { "stapel lint: $required is required" }
        return map
    }
}

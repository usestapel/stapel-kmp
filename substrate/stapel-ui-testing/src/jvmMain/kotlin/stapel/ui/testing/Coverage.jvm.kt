package stapel.ui.testing

import java.io.File

internal actual fun appendCoverageLine(line: String) {
    val file = File(System.getProperty("stapel.uicanon.coverage") ?: "build/ui-canon/coverage.jsonl")
    file.absoluteFile.parentFile?.mkdirs()
    file.appendText(line + "\n")
}

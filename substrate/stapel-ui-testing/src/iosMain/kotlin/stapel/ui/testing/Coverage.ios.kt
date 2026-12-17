package stapel.ui.testing

internal actual fun appendCoverageLine(line: String) {
    // No file system the test runner reads back: the line stays in scenarioLines.
}

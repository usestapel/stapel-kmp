import XCTest

/// The assembled app in a real app window, for the eyes: sign-in against the combined stand
/// (samples/shop-mobile/stand/stand.sh), the permissions layer's notification sheet after sign-in, home in
/// the build's skin (glass: the floating navigation island), the chat tab. Screenshots go to the host
/// directory `STAPEL_SHOTS`. Runs only under `scripts/ios-smoke.sh --chat`; skipped otherwise.
final class ChatUITests: XCTestCase {
    private let env = ProcessInfo.processInfo.environment
    private let timeout: TimeInterval = 30

    override func setUp() {
        continueAfterFailure = false
    }

    private func node(_ app: XCUIApplication, _ tag: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: tag).firstMatch
    }

    private func waitFor(_ app: XCUIApplication, _ tag: String, _ message: String) -> XCUIElement {
        let element = node(app, tag)
        XCTAssertTrue(element.waitForExistence(timeout: timeout), message)
        return element
    }

    private func type(_ app: XCUIApplication, into tag: String, _ text: String) {
        let field = waitFor(app, tag, "field \(tag)")
        let editable = field.descendants(matching: .textField).firstMatch.exists ? field.descendants(matching: .textField).firstMatch : field
        editable.tap()
        editable.typeText(text)
    }

    private func shot(_ dir: String, _ name: String) {
        Thread.sleep(forTimeInterval: 1.5) // let animations settle
        let png = XCUIScreen.main.screenshot().pngRepresentation
        FileManager.default.createFile(atPath: "\(dir)/\(name).png", contents: png)
    }

    func testTheAssembledAppInAWindow() throws {
        guard let dir = env["STAPEL_SHOTS"] else { throw XCTSkip("run by scripts/ios-smoke.sh --chat") }
        let stand = env["STAPEL_STAND_URL"] ?? "http://127.0.0.1:18791/"
        let app = XCUIApplication()
        app.launchArguments = ["-stapelBaseUrl", stand, "-stapelLogFile", "chat-markers.log"]
        app.launch()

        _ = waitFor(app, "auth.sign_in", "sign-in")
        type(app, into: "auth.sign_in.identifier", "chat+\(UInt32.random(in: 0...UInt32.max))@example.com")
        node(app, "auth.sign_in.send_code").tap()
        _ = waitFor(app, "auth.code.mock_hint", "prototype posture: the mock-delivery hint")
        type(app, into: "auth.code.field", "0000")
        // Signed in: push's opportunistic prompt (the layer's sheet) comes over home at once; while it is
        // up the dialog window is the accessibility tree, so home is checked after it.
        _ = waitFor(app, "stapel.permissions.prompt", "signed in: the layer's notification prompt after sign-in")
        shot(dir, "ios-01-permission-sheet")
        waitFor(app, "stapel.permissions.secondary", "its \"Not now\"").tap()
        XCTAssertFalse(node(app, "stapel.permissions.prompt").waitForExistence(timeout: 3), "the prompt is gone")
        _ = waitFor(app, "shop.home", "on home")
        shot(dir, "ios-02-home")

        let bar = waitFor(app, "stapel.shell.bar", "the navigation bar")
        let window = app.windows.firstMatch.frame
        // Recorded for the script (glass: the island is narrower than the window; material: docked).
        FileManager.default.createFile(atPath: "\(dir)/ios-bar.txt", contents: "bar=\(bar.frame.width) window=\(window.width)\n".data(using: .utf8))
        let messages = bar.descendants(matching: .any).matching(NSPredicate(format: "label IN %@", ["Messages", "Сообщения"])).firstMatch
        if messages.waitForExistence(timeout: 5) {
            messages.tap()
        } else {
            // Observed on iOS 27: the island's destinations are not exposed under the bar's element in the
            // accessibility tree; the chat tab is the second of the island's five, tapped where it is drawn.
            bar.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.5)).tap()
        }
        _ = waitFor(app, "chat.list", "the conversation list")
        shot(dir, "ios-03-chat-list")
    }
}

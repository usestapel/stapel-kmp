# stapel-ui-testing

Test kit for Stapel UI: `StapelTestContent { }` / `ComposeUiTest.setStapelContent { }` (test tags on, a
`RecordingAnalytics` bound), `hasInteraction(tracking)`, `act(event, key) { performClick() }` (finds the
element by its interaction identity, performs, asserts exactly one record), `see(mark, key)` and
`runScenario(id, variant) { }`, which writes scenario coverage lines for the `stapel-ui-canon coverage` gate.

Coordinates: `io.github.usestapel:stapel-ui-testing` (in an app's `commonTest`).

```kotlin
@Test fun savesAnOrder() = runComposeUiTest {
    setStapelContent { OrderScreen() }
    runScenario("orders.save") {
        act(OrderEvents.Saved)
        act(OrderEvents.Opened, key = order.id)
        see(OrderMarks.Total)
    }
}
```

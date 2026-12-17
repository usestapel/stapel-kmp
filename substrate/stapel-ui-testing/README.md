# stapel-ui-testing

Test kit for Stapel UI: `ComposeUiTest.setStapelContent { }` (test tags on, a recording analytics bound,
the canon strict) returns this test's `StapelUi`: `act(event, key) { performClick() }` finds the element by
its interaction identity, performs, waits up to `settle` and asserts exactly one record from that element
(none for a mark, a flow step or an opt-out); `see(mark, key)`; `scenario(id, variant) { }` writes scenario
coverage lines for the `stapel-ui-canon coverage` gate. `hasInteraction(tracking)` is the matcher.

Coordinates: `io.github.usestapel:stapel-ui-testing` (in an app's `commonTest`).

```kotlin
@Test fun savesAnOrder() = runComposeUiTest {
    val ui = setStapelContent { OrderScreen() }
    ui.scenario("orders.save") {
        act(OrderEvents.Saved)
        act(OrderEvents.Opened, key = order.id)
        see(OrderMarks.Total)
    }
}
```

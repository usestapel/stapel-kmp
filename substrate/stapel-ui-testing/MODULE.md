# stapel-ui-testing — module map

Rank 12 substrate-ui (above `stapel-ui`; uses `stapel-analytics-testing`).

- **Provides:** `StapelUi` (one per test: `analytics`, `records`, `act(event, key, action)`, `see(mark, key)`,
  `scenario(id, variant) { }`, `scenarioLines`, `settle`), `ComposeUiTest.setStapelContent { }` (returns
  it), `StapelTestContent(ui) { }`, `tagOf(tracking, key)`, `hasInteraction(tracking, key)`.
- **Why it exists:** test tags are off by default (`LocalStapelTestTags`); a test turns them on here, and
  finds elements by the identity their event or mark declares, never by a second string.
- **Invariants:** `act` fails unless the interaction recorded exactly one `track` of a recording event,
  coming from that very element (`StapelUi.Record.id`, key included: the seam tells the kit's analytics the
  identity through `stapel.runtime.InteractionObserver`, so a record from another row fails), and every
  recorded prop is at most 64 characters without whitespace (the hub's `pii rejected` rule); for a mark, a
  flow step or an opt-out it fails on any `track` at all. A record that arrives after the action (a
  scroll's settle, a blur) is waited for: the test clock advances in 50 ms steps up to `settle` (500 ms by
  default). A keyless identity tagging two elements fails with both semantics paths. No state is global:
  each `StapelUi` holds its own records and scenario. `StapelTestContent` turns
  `CanonViolations.strict` on (a canon violation throws).
- **Coverage lines:** inside `ui.scenario`, every `act` / `see` appends
  `{"scenario","variant","id","kind"}` (kind `event` for a recording event, `mark` for anything else — the
  web's line, so one coverage gate reads both stacks) to the file named by the system property
  `stapel.uicanon.coverage`, default `build/ui-canon/coverage.jsonl` (relative to the test's working
  directory). JVM and Android host tests write the file; every platform keeps them in `ui.scenarioLines`.
- **Not here:** the scenario format and the coverage gate (`stapel-ui-canon`, stapel-tools).

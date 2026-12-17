# stapel-ui-testing — module map

Rank 12 substrate-ui (above `stapel-ui`; uses `stapel-analytics-testing`).

- **Provides:** `StapelTestContent`, `ComposeUiTest.setStapelContent`, `ComposeUiTest.recordedAnalytics`,
  `tagOf(tracking, key)`, `hasInteraction(tracking, key)`, `ComposeUiTest.act(event, key, action)`,
  `ComposeUiTest.see(mark, key)`, `runScenario(id, variant, block)`, `scenarioLines`.
- **Why it exists:** test tags are off by default (`LocalStapelTestTags`); a test turns them on here, and
  finds elements by the identity their event or mark declares, never by a second string.
- **Invariants:** `act` fails unless the interaction recorded exactly one `track` of a recording event
  (zero for a mark, a flow step or an opt-out) and every recorded string prop is at most 64 characters
  without whitespace (the hub's `pii rejected` rule); a keyless identity tagging two elements fails with
  both semantics paths. The last composed `StapelTestContent` is the one `act` reads (one per test).
- **Coverage lines:** inside `runScenario`, every `act` / `see` appends
  `{"scenario","variant","id","kind"}` (kind `event` for a recording event, `mark` for anything else — the
  web's line, so one coverage gate reads both stacks) to the file named by the system property
  `stapel.uicanon.coverage`, default `build/ui-canon/coverage.jsonl` (relative to the test's working
  directory). JVM and Android host tests write the file; on iOS and in the browser the lines are kept in
  `scenarioLines` only.
- **Not here:** the scenario format and the coverage gate (`stapel-ui-canon`, stapel-tools).

# Factory request baseline

**Measurement pending.** The focused Gradle invocation stopped before compilation because
the build environment lacked Java. No journal was collected. Neither zero traffic nor a
repeating caller has been established. The scanner change was prepared before the
two matching runs could be obtained. Confirm attribution at the pinned revision before rollout.

Production revision `ebfd33042076b31c55b1d5c78f5c625f6d865338` and test harness
`9dd7ebda022421645d56c0d7e45468a1358274a9` have the same production code.

## Reproduce

Use the harness revision with JDK 25 and Docker for Quarkus Dev Services. Run from the
repository root with a fresh test database. The test profile disables the scheduled work
scans, activity, effects and outbox jobs. The method filter isolates one GitHub parity
fixture. Keep build logs and the full test XML local.

```bash
set -euo pipefail
results=$(mktemp -d)
for run in 1 2; do
  ./gradlew :spire-orchestrator:test \
    --tests dev.codespire.orchestrator.work.WorkItemIntakeIT.requestBaseline \
    --rerun-tasks >"$results/build-$run.log" 2>&1
  grep -oE 'TEST_(HTTP|PORT|SWEEPS) [A-Za-z0-9 |_-]+' \
    spire-orchestrator/build/test-results/test/TEST-dev.codespire.orchestrator.work.WorkItemIntakeIT.xml \
    >"$results/trace-$run"
done
diff -u "$results/trace-1" "$results/trace-2"
cat "$results/trace-1"
```

## Measurement window

Each run covers these calls in order. The window is defined by completed operations.
The test uses the real GitHub adapter and a private WireMock server.

- Setup includes source registration and actor lookup. Discovery starts empty.
  Page one contains eleven unlabelled items, TEST-I1 through TEST-I11, to cross the
  ten-item reconciliation bound. Page two contains TEST-A, with the authorized label
  event on its second timeline page.
- A separate resume starts TEST-A's specification attempt using a test phase capability.
  The test checks for one active item and eleven idle `not_eligible` items.
- Two unchanged cycles use the same responses. Each cycle, including discovery, calls
  `WorkSourceScanner.scan` until both the batch and cursor clear and checks for leftover
  candidates. TEST_SWEEPS reports actual invocations per cycle.
- Two GitHub activity drains precede two drains with a polling-capable test port on the
  same rows. TEST_PORT reports client creations per drain and activity pages per item.
  The control returns empty comment pages and fails on issue or timeline access.
  Keep these port counts separate from HTTP totals.
- Two signed label deliveries each go through `WorkItemIntake.accept` twice, once
  for delivery and once for identical redelivery. TEST-A still has the label.
  TEST-I1 receives a stale hint while its authoritative labels remain empty.
- A separate transition observation rechecks TEST-A. A phase comment dispatch through
  `WorkSourceEffects` and replay of the same effect end the window.

## Scanner regression checks

Commit `827da464` adds the post-change assertions to the earlier scanner. Run the focused
test there to check that the idle assertion fails, then on the changed scanner to check
that it passes. Use the original pinned harness above for complete pre-change journals.
The assertions require two issue reads and one timeline page per idle fixture on discovery,
then zero of each on both unchanged cycles. Each cycle must still fetch both list pages
once and read TEST-A twice with both timeline pages. These are test expectations.
The Java runs and the comparison are pending.

## Results and attribution

Pending successful execution and repeat comparison. Paste the TEST_HTTP rows below
after stripping the marker. Retain zero rows and report TEST_SWEEPS and TEST_PORT alongside.

| Caller | Fixture | Metadata GET | List GET | Issue GET | Timeline GET page 1 | Timeline GET page 2 | Comment GET | Comment POST | Total |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|

TEST-shared holds repository and actor metadata and list requests without an item
identity. Each caller window ends with a comparison of all categorized requests against
the full journal size and a check for unmatched requests before resetting the journal.
Positive controls check both list pages, repeated active issue reads, both active timeline
pages, comment lookup and write, and the active polling port.

Compare each idle row across both unchanged cycles and both activity drains to identify
recurring reads. Keep discovery, deliveries, transition checks and writes separate.
Account-wide estimates cannot establish attribution. Live before and after totals remain
pending operator measurement.

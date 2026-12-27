# Check repair evidence: read far enough, and read the annotations

Status: design, 2026-12-22. Ref artyomsv/code-spire#663. Built on the same branch.

## Intent

A check repair starts whenever the failed job names its error. Today it gives up, because it looks only at the end of
the log, and the operator is told to check access that was never the problem.

## Why (evidence)

The job logs and annotations of artyomsv/code-spire#650 and artyomsv/code-spire#651, read from the Actions API on
2026-12-22:

- The compile error of artyomsv/code-spire#650 stands 209 to 251 lines from the end, 16 to 20 KiB back. The rest is
  Gradle's epilogue and the steps that run after a failure (upload, cache, job summary, cleanup).
- The last `FAIL` line of artyomsv/code-spire#651 stands 837 lines and 24 KiB from the end; the first 1349 and 55 KiB.
- A log can be large: one of them is 1.8 MB.
- GitHub holds the file and line of the four failures of artyomsv/code-spire#651 as annotations. For
  artyomsv/code-spire#650 the only failure annotation is `.github`, "Process completed with exit code 1".

## Goals

- Both logs give a target; the target names the file and the line.
- Only structure reaches the fixer, as before: never the text of a log line or of an annotation.
- The hand-off says which of two things happened: a read failed, or everything was read and nothing named a place.

## Non-goals

Which checks are repaired, and the limits of the loop (the ticket's own scope). A larger number of facts per job.

## Approaches

1. **A larger bound only.** Simple. The steps after the failure and before it are then scanned too, so more unrelated
   lines can take the four places.
2. **A larger bound, and inside it only the steps that failed** (chosen). GitHub ends a failed `run:` step with
   `##[error]Process completed with exit code N` and starts each step with `##[group]Run `. A log without that mark is
   scanned whole.
3. **Annotations only.** Exact, but a tool without a reporter writes none: artyomsv/code-spire#650 would stay stuck.

Annotations are the second source beside 2.

## Design

- The reader takes the CI log limit, 256 KiB by default, and the 100-line bound goes. The scan runs from the end and stops at four
  facts. It also stops when its thread is interrupted, so the 20-second budget holds.
- `DiffSource.fetchCheckAnnotations(repo, runRef)` gives `CheckAnnotation(path, line)`: failures only, one page of 100.
  The record has no message, so no caller can quote one. `FailedCheck.runRef` is the check run's own id; GitHub does not
  promise that it equals the job id in `logRef`. A check run of another app has annotations too.
- A path counts only when it has the shape of a source file, after the same scrub as a log line.
- Log facts come first, because they carry the error code. An annotation at a place the log names is not repeated. A bare
  "file FAILED" gives way to annotations in that file. Four facts per job, as before.
- `WorkReviewChecks.Outcome.UNLOCATED` hands over with `review_fix_checks_unlocated`: every log and annotation list was
  read, and none names a place. `INSUFFICIENT` keeps `review_fix_checks_insufficient` for reads that failed, a log not
  read to its end, and a set the repair cannot take.

## The limit is a setting, and a longer log is reported (operator, 2026-12-22)

- Settings → General, "CI log limit (KiB)": 16 to 4096, empty means 256. The upper bound keeps twelve logs inside the
  20-second budget.
- When a log is longer than the limit, the work item shows a warning under Review: how many logs, the limit, and the real
  size of the largest. The warning also shows when a repair started. The next read of the checks replaces or removes it.
- The adapter already reads a log to its end to find its tail, so the size costs nothing. It stops at 16 MiB; then the
  size is what the host declares, or unknown.

## Left open

Live proof is the ticket's own acceptance: after the release, Recheck on the items of artyomsv/code-spire#646 and
artyomsv/code-spire#642.

---
headline: A failed agent review shows the error the agent reported
---
- The review page named only a code such as `HARNESS_EXIT_NONZERO`. It now also shows the detail of the failed run.
- A Codex run that fails after the agent already produced output now keeps the error Codex reported, for example a
  prompt that OpenAI flagged. Before, the run said only `exit 1`.
- A failed Codex run also names its Codex session ID, so you can give it to OpenAI in a report.

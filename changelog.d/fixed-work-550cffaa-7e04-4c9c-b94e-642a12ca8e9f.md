---
headline: Check repair can recover from a stalled GitHub job log without a manual Recheck
---
- After five seconds waiting for a log body, check repair discards the partial log and tries
  once more if time remains. Each timeout warns with job ID, HTTP version, response status, bytes read
  and declared length or `unknown` without exposing log contents.

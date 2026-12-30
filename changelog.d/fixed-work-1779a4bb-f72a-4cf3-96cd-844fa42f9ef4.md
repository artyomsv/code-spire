---
headline: Generated specifications and plans retry transient failures without holding a slot
---
- The run detail and one worker warning show the fault category and any HTTP status.
  Use the run ID to match them without exposing registry addresses or credentials.
- Only a direct 404 for the requested manifest reports a missing image.
- Kubernetes can retry a transient registry read twice while the run holds its slot.
  Each attempt has up to 30 seconds within the 90-second lookup. Waits default to
  250 ms then 750 ms, with at most two seconds total. A longer requested wait ends the check.
- After a restart, a recorded specification or plan failure keeps its original outcome
  and counts usage once.
- Each generated phase gets two retries per generation, due after one minute and then
  five minutes. The next draft sweep queues the run. Permanent failures and exhausted
  retries wait for manual recovery. Previously parked items stay parked.
- The work-item page links each specification and plan run, shows its outcome and
  retries used, and gives the earliest next start or explains when to intervene.

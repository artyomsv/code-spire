---
headline: Proxy image checks distinguish registry read failures from missing images
---
- The run detail and one worker warning show the fault category and any HTTP status.
  Use the run ID to match them without exposing registry addresses or credentials.
- Only a direct 404 for the requested manifest reports a missing image.
- Kubernetes can retry a transient registry read twice while the run holds its slot.
  Each attempt has up to 30 seconds within the 90-second lookup. Waits default to
  250 ms then 750 ms, with at most two seconds total. A longer requested wait ends the check.
- After a restart, a recorded specification or plan failure keeps its original outcome
  and counts usage once.

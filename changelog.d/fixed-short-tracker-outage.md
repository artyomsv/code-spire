---
headline: A short outage of the tracker no longer stops a work item
refs: artyomsv/code-spire#825
---
- When the ticket could not be read at the moment of a delivery or of the start of a build, the item stopped, and a finished build was not
  pushed. Now the work waits, asks again each minute or when the rate limit ends, and goes on by itself. After 2 hours without an answer
  it stops as before. A restart of the server begins the 2 hours again. A work item that stopped before this update does not go on by itself.

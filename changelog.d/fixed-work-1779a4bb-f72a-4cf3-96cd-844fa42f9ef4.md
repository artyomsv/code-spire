---
headline: Proxy image checks distinguish registry read failures from missing images
---
- The run detail and one worker warning show the fault category and any HTTP status.
  Use the run ID to match them without exposing registry addresses or credentials.
- Only a direct 404 for the requested manifest reports a missing image.

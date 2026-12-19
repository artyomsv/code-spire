---
headline: Open work items no longer use up the GitHub rate limit
---
- With open work items, the orchestrator sent one GitHub request for each of up to 20 items every 30 seconds, also
  when nothing happened: about 2,400 requests an hour on the factory account, of the 5,000 GitHub allows. It asked
  each tracker whether it polls for comments, and asking cost a request. GitHub and GitLab never poll, so they are no
  longer asked. Jira Cloud works as before.

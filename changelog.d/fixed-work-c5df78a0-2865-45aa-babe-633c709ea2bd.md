---
headline: Scans and issue notifications complete idle work when a ticket closes
---
- Full scans check unfinished tickets even when the tracker lists no issues. They resume
  after a pause or restart without repeating completed checks.
- If work or an open pull request blocks completion, later scans recheck the ticket
  without waiting for another notification. Reopening cancels the pending check.
- With notifications disabled, incremental scans on GitHub, GitLab and Jira also check
  changed tickets for closure, even if someone removed the last factory label.
- GitHub and GitLab issue notifications check the current ticket even without a label
  change. A delayed close after reopening leaves the item open.
- GitHub and GitLab report whether an issue is open or closed. Jira uses the status category,
  so a translated or renamed status keeps its meaning.
- Missing or unrecognized state leaves the ticket's state unknown.
- When an idle item completes because its ticket closed outside the factory, outstanding
  approvals leave the queue and remain in decision history. Late answers cannot restart it.
- Queued or running work, open pull requests and uncertain publication or merge outcomes
  keep their place. A stopped review can finish once the forge confirms its pull request
  closed without merging. A factory merge keeps its usual ticket actions.
- Reopening a ticket leaves its completed work item in history. An administrator can
  start a new generation under current policy once the tracker confirms the ticket is open.
- Work items shows **Completed** under **Finished** and explains “The ticket was closed outside the factory.”
  The last phase stays visible. The list counts and approval alerts update without a reload.

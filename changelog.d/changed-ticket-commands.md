---
headline: Answer a decision on the ticket with /approve or /reject; comments no longer pause work
refs: artyomsv/code-spire#621, artyomsv/code-spire#614
---
- `/approve` or `/reject` alone answers the only open decision of a ticket, when an allowed person writes it more than 30 seconds after the decision
  opened. A decision about protected files is answered in the dashboard only.
- The factory's comment with a specification, a plan or a preparation ends with the complete commands to copy, when it opens a decision.
- When an allowed person writes a command that cannot be used, on a ticket that the factory works on, it gets one reply with the reason and, while a decision that a comment can answer is open, the right command. A command in a restricted comment gets no reply, because everyone who reads the ticket would read it; neither does one that is restricted or deleted on Jira or GitLab before the reply is posted. A command on a pull request gets one only when the ticket is in the same GitHub repository.
- No comment on a ticket pauses factory work now, and none changes a ticket that the factory never started. A push to the branch or an ordinary comment by a person on the pull request still does.
- A specification, a plan, a reply or the comment and ticket close after a merge that a tracker outage or a slow tracker stopped before anything was sent is now tried again, on GitHub and GitLab tickets; on Jira this holds for the comments.
- `/fix`, `/review`, `/finding`, `/approve` and `/reject` on the pull request, from a person with push access, no longer pause work.
- Upgrading: use the short commands only when the gateway and the orchestrator are both updated. With the older orchestrator, `/approve` alone still pauses the item.

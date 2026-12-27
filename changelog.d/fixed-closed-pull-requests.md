---
headline: A review no longer stays open when the message that its pull request closed was lost
refs: artyomsv/code-spire#777
---
- GitHub does not send a failed webhook again. When the "closed" one was lost, the review stayed open and its restarts failed on a branch that was gone. Now each GitHub repository is checked once per hour, and such a review becomes merged or closed. Its history says that the hourly check found it.
- A review that waits for checks starts no run when its pull request is already merged or closed.
- The bell no longer shows a review of a merged or closed pull request that failed or gave no usable result.
- GitLab and Bitbucket are not checked yet. There is nothing to do at an update.

---
headline: GitHub bot reviews and comments no longer pause factory work
refs: artyomsv/code-spire#656
---
- If a bot push moves the pull request to a different commit during review, the factory hands the item to the operator. Human takeover still requires an operator to resume work. Before you go back to an older version, stop items that were handed over this way.
- Bots are the accounts that GitHub marks as bots, such as apps, and the repository's own reviewer and factory accounts. Any other ordinary account counts as a person, also when a script uses it.
- External comments stay out of factory fix targets.
- For GitHub, the dashboard shows who paused work and what they did beside **Recheck and resume**. Older pauses, and those on GitLab and Bitbucket, show the account id. Later comments and pushes leave the original cause visible.

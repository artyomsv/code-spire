---
headline: GitHub bot reviews and comments no longer pause factory work
refs: artyomsv/code-spire#656
---
- If a bot push moves the pull request to a different commit during review, the factory hands the item to the operator. Human takeover still requires an operator to resume work.
- External comments stay out of factory fix targets.
- The dashboard shows who paused work and what they did beside **Recheck and resume**. Later comments and pushes leave the original cause visible.

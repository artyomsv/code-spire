---
headline: Failed GitHub Actions jobs can run again before a work item asks a person
refs: artyomsv/code-spire#788
---
- When Review is `auto` and a review was skipped because GitHub Actions jobs of a factory pull request failed, the factory runs the failed jobs again if no failed check names a place in the code (a failed download, for example). It does so at most twice for each review attempt, and asks a person when they stay red. Automatic restart of skipped reviews must be on. A workflow run with a cancelled job or with more than 100 jobs is not run again.
- GitHub runs all failed jobs of that workflow run again, and the jobs that depend on them.
- The token of the factory account on GitHub needs the permission **Actions: Read and write** for this. Without it, the work item waits for a person as before and its page names the permission.
- When the checks of a skipped review of a work item pass later, the factory tries to start the review itself. It needs a reviewer account that works, or a person is asked.

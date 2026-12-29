---
headline: Failed CI checks run again before a work item asks a person
refs: artyomsv/code-spire#788
---
- When a check of a factory pull request fails and names no place in the code (a failed download, for example), the factory now runs the failed checks again, at most twice. It asks a person only when they stay red. The token of the factory account on GitHub needs the permission **Actions: Read and write** for this. Without it, the work item waits for a person as before and its page names the permission.

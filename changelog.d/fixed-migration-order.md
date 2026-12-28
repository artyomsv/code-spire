---
headline: A conflict repair gives its database migrations numbers above the base's
refs: artyomsv/code-spire#732
---
- The factory now tells the agent that repairs a conflict to give each new database migration a number above the highest one of the base branch. Before, a lower number could be merged, and an application that uses Flyway then did not start.

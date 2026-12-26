---
headline: A new profile version can move the repositories that use the profile in the same step
---
- When you save a new version of a profile, the repositories that use the profile can move to it at once. Before, you changed each repository by hand.
- Either every named repository moves or nothing changes. If the policy of a named repository changed since the list on screen was read, the save is refused, the panel stays open and the list is read again.
- A move has the effect of a changed policy, as before: an open approval must be answered again, and a build that waits to start can be refused.
- The Factory tab of a repository offers each profile at its newest version only. An older version that is already
  selected stays until you change it. To go back to an older version, create a new version from it on the Profiles page.
- The Profiles page shows each profile once, with its older versions under it. This replaces the button that showed all
  superseded versions.
- A policy change that is refused now says why.

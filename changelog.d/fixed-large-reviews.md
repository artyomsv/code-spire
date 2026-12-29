---
headline: A large review is posted again, and a refused one can start again by itself
refs: artyomsv/code-spire#721
---
- On GitHub, one review now takes at most 50 inline comments, the most severe first. The other comments follow one by one for up to 4 minutes, and the text of the review lists what is left, as far as it fits. Before, GitHub refused a review with about 100 comments on every try.
- When GitHub still refuses a review because of its limits, the automatic restart schedules a new review, not before the time that GitHub asks for. Automatic restart of failed reviews must be on, and its limits apply. When you save its settings, a restart that waits can come earlier. Each restart is a new review with its own cost.
- After the update, a review that used up its tries on such a refusal in the last 7 days is scheduled to start again if it has no restart yet. It starts only when automatic restart is on and the pull request is still open at the same commit.

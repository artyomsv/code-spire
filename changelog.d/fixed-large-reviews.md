---
headline: A large review is posted again, and a refused one starts again by itself
refs: artyomsv/code-spire#721
---
- One review now takes at most 50 inline comments, the most severe first, and the other comments follow one by one. Before, GitHub refused a review with about 100 comments on every try.
- When GitHub still refuses a review because of its limits, the automatic restart reviews the pull request again, not before the time that GitHub asks for. Before, the review stayed failed until a person started it.
- After the update, a review that used up its tries on such a refusal in the last 7 days is scheduled to start again, if automatic restart is on and the pull request is still open at the same commit. Each one is a new review with its own cost.

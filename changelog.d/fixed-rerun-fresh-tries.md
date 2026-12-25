---
headline: A Re-run gets every try, and a review whose post was not confirmed is looked for
refs: artyomsv/code-spire#727
---
- After a review had used all its automatic tries, a Re-run on the same commit got only one. It now starts with the full number. The costs of the two runs stay separate.
- When GitHub saves a review but its answer is lost, the reviewer now looks for the review up to three times before it reports a failure, also on the last try. The waits between take about 15 seconds together. A review that is found is kept, and no second one is posted. A review that GitHub shows only after the last look is still reported as failed when no try is left.
- On GitHub, the post of a review may now take 60 seconds instead of 10.
- The review worker now refuses to start when `SPIRE_KAFKA_ACK_MAX_AGE_MS` is 780000 or less, also when you made the time limit of a model call short. The default, 1800000, is fine.
- Upgrading: stop the old review worker before the new one starts. The old one can report a wrong comment thread when it takes over a half-finished post.

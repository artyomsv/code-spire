---
headline: A Re-run gets every automatic try, and a review that GitHub saved is no longer reported as failed
refs: artyomsv/code-spire#727
---
- After a review had used all its automatic tries, a Re-run on the same commit got only one. It now starts with the full number. The costs of the two runs stay separate.
- When GitHub saves a review but its answer is lost, the reviewer now looks for the review before it reports a failure, also on the last try. A review that is found completes the round, and no second one is posted.
- The post of a review may now take 60 seconds instead of 10.
- The review worker now needs `SPIRE_KAFKA_ACK_MAX_AGE_MS` above 540000. The default, 1800000, is fine.

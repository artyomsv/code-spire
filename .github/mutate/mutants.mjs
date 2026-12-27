export const G={
 "remove": [
  {
   "id": "774.56-declined-continue-removes-the-claims",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkContinuedReviewClaimsIT",
   "expect": [
    "WorkContinuedReviewClaimsIT.aDeclinedContinueRemovesNothing"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ReviewRerunService.java",
     "        } else {\n            Optional<ReviewStartGate.AcceptedRun> accepted = reviewStart.admitHolding(admission);\n",
     "        } else {\n            headClaims.clear(id, head);\n            Optional<ReviewStartGate.AcceptedRun> accepted = reviewStart.admitHolding(admission);\n"
    ]
   ],
   "param": []
  },
  {
   "id": "774.63-declined-continue-forgets-the-restart",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkContinuedReviewClaimsIT",
   "expect": [
    "WorkContinuedReviewClaimsIT.aDeclinedContinueRemovesNothing"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ReviewRerunService.java",
     "        } else {\n            Optional<ReviewStartGate.AcceptedRun> accepted = reviewStart.admitHolding(admission);\n",
     "        } else {\n            restarts.forget(id);\n            Optional<ReviewStartGate.AcceptedRun> accepted = reviewStart.admitHolding(admission);\n"
    ]
   ],
   "param": []
  },
  {
   "id": "774.57-removes-the-claims-of-every-head",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkContinuedReviewClaimsIT",
   "expect": [
    "WorkContinuedReviewClaimsIT.aRoundThatCameRightAfterContinueKeepsItsWork",
    "WorkContinuedReviewClaimsIT.aCrashAfterTheAppendIsCleanedUpOnceAndNeverRemovesTheRoundsOwnAnswer"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ReviewRerunService.java",
     "        headClaims.clearBefore(id, head, run.round());\n",
     "        projection.clearWorkerIdempotency(id);\n"
    ]
   ],
   "param": []
  },
  {
   "id": "774.58-old-answer-stays",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkContinuedReviewClaimsIT",
   "expect": [
    "WorkContinuedReviewClaimsIT.anAcceptedContinueRemovesTheOldAnswerOfItsHeadBeforeTheWorkerIsAsked"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ReviewRerunService.java",
     "        headClaims.clearBefore(id, head, run.round());\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "774.59-removes-after-the-worker-was-asked",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkContinuedReviewClaimsIT",
   "expect": [
    "WorkContinuedReviewClaimsIT.anAcceptedContinueRemovesTheOldAnswerOfItsHeadBeforeTheWorkerIsAsked"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ReviewRerunService.java",
     "        headClaims.clearBefore(id, head, run.round());\n",
     ""
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ReviewRerunService.java",
     "        reviewStart.begin(new ActionCommand.FetchDiff(id, repo, pr, head, credential, untrusted), run);\n",
     "        reviewStart.begin(new ActionCommand.FetchDiff(id, repo, pr, head, credential, untrusted), run);\n        headClaims.clearBefore(id, head, run.round());\n"
    ]
   ],
   "param": []
  }
 ],
 "crash": [
  {
   "id": "774.60-recovered-round-removes-nothing",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkContinuedReviewClaimsIT",
   "expect": [
    "WorkContinuedReviewClaimsIT.aCrashAfterTheAppendIsCleanedUpOnceAndNeverRemovesTheRoundsOwnAnswer"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ReviewRerunService.java",
     "        headClaims.clearBefore(id, head, run.round());\n",
     ""
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ReviewRerunService.java",
     "            run = accepted.orElseThrow();\n",
     "            run = accepted.orElseThrow();\n            headClaims.clearBefore(id, head, run.round());\n"
    ]
   ],
   "param": []
  },
  {
   "id": "774.61-removes-the-answer-of-the-round",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkContinuedReviewClaimsIT",
   "expect": [
    "WorkContinuedReviewClaimsIT.aCrashAfterTheAppendIsCleanedUpOnceAndNeverRemovesTheRoundsOwnAnswer"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/RevivedHeadClaims.java",
     "statement.setInt(5, round)",
     "statement.setInt(5, Integer.MAX_VALUE)"
    ]
   ],
   "param": []
  },
  {
   "id": "774.62-waiting-round-counts-as-sent",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkContinuedReviewClaimsIT",
   "expect": [
    "WorkContinuedReviewClaimsIT.aRoundThatStillWaitsForItsChecksHasNoAnswerOfItsOwn"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/RevivedHeadClaims.java",
     "w.state IN ('admitted', 'waiting')",
     "w.state = 'admitted'"
    ]
   ],
   "param": []
  }
 ],
 "attempt": [
  {
   "id": "774.also-changed",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkResumedReviewHeadIT --tests *.WorkReviewerRequestIT --tests *.WorkReviewIT",
   "edits": []
  },
  {
   "id": "774.64-asks-after-a-takeover",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestAttemptIT",
   "expect": [
    "WorkReviewerRequestAttemptIT.aTakeoverDuringTheLastBranchReadGivesTheClaimBack",
    "WorkReviewerRequestAttemptIT.theRequestForARoundThatBeganIsNotWantedAfterATakeover"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkContinuedReview.java",
     "(begun || stillThere(item)) && stillCurrent(item)",
     "begun || stillThere(item)"
    ]
   ],
   "param": []
  },
  {
   "id": "774.65-ordinary-request-after-a-takeover",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestAttemptIT",
   "expect": [
    "WorkReviewerRequestAttemptIT.anOrdinaryRequestIsNotWantedAfterATakeover"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkReview.java",
     "()->sameAttempt(item,store.load(id))",
     "()->true"
    ]
   ],
   "param": []
  }
 ]
};

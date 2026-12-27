export const G={
 "ask": [
  {
   "id": "774.8-refusal-has-no-pause",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT",
   "expect": [
    "WorkReviewerRequestIT.aRefusalIsShownAndAskedAgainUntilTheForgeAccepts"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkReviewerRequests.java",
     "\" ELSE \" + REFUSAL_MINUTES + \" END))\"",
     "\" ELSE \" + 0 + \" END))\""
    ]
   ],
   "param": []
  },
  {
   "id": "774.9-any-receipt-settles",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT",
   "expect": [
    "WorkReviewerRequestIT.aRefusalIsShownAndAskedAgainUntilTheForgeAccepts",
    "WorkReviewerRequestIT.aRefusalAfterContinueIsAskedAgainToo"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkReviewerRequests.java",
     "outcome=excluded.outcome, created_at=now() WHERE \" + DUE, item, claim",
     "outcome=excluded.outcome, created_at=now() WHERE false\", item, claim"
    ]
   ],
   "param": []
  },
  {
   "id": "774.10-refusal-keeps-its-first-time",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT",
   "expect": [
    "WorkReviewerRequestIT.aRefusalIsShownAndAskedAgainUntilTheForgeAccepts"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkReviewerRequests.java",
     "outcome=excluded.outcome, created_at=now()",
     "outcome=excluded.outcome"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkReviewerRequests.java",
     "SET outcome=?, created_at=now()",
     "SET outcome=?"
    ]
   ],
   "param": []
  },
  {
   "id": "774.38-asks-without-the-claim",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT",
   "expect": [
    "WorkReviewerRequestIT.onlyOneInstanceAsksAtATime"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkReviewerRequests.java",
     "if (!claimed(item, claim)) return;",
     "claimed(item, claim);"
    ]
   ],
   "param": []
  },
  {
   "id": "774.39-claim-takes-any-receipt",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT",
   "expect": [
    "WorkReviewerRequestIT.onlyOneInstanceAsksAtATime"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkReviewerRequests.java",
     "outcome=excluded.outcome, created_at=now() WHERE \" + DUE, item, claim",
     "outcome=excluded.outcome, created_at=now() WHERE true\", item, claim"
    ]
   ],
   "param": []
  }
 ],
 "answer": [
  {
   "id": "774.36-asks-for-a-moved-branch",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT",
   "expect": [
    "WorkReviewerRequestIT.aBranchThatMovedBeforeTheNextRequestIsHandedOver",
    "WorkReviewerRequestIT.whileTheBranchCannotBeReadNobodyIsAskedAndItIsReadAfterAPause"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkContinuedReview.java",
     "return !headMoved(item);",
     "return true;"
    ]
   ],
   "param": []
  },
  {
   "id": "774.37-no-pause-before-a-request",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT",
   "expect": [
    "WorkReviewerRequestIT.whileTheBranchCannotBeReadNobodyIsAskedAndItIsReadAfterAPause"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkContinuedReview.java",
     "        if (paused(item)) return false;\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "774.40-keeps-a-try-with-no-answer",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT",
   "expect": [
    "WorkReviewerRequestIT.aRequestWithoutAnAnswerEndsTheOldRefusal"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkReviewerRequests.java",
     "            if (outcome == null) giveBack(item, claim);\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "774.41-shows-the-try-as-a-refusal",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT",
   "expect": [
    "WorkReviewerRequestIT.aRequestWithoutAnAnswerEndsTheOldRefusal"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkReviewerRequests.java",
     " && !outcome.startsWith(ASKING)",
     ""
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkReviewerRequests.java",
     "            if (outcome == null) giveBack(item, claim);\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "774.42-late-answer-replaces-another",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT",
   "expect": [
    "WorkReviewerRequestIT.aLateRefusalNeverReplacesAnAcceptedRequest"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkReviewerRequests.java",
     "created_at=now() WHERE outcome=?",
     "created_at=now() WHERE ?<>''"
    ]
   ],
   "param": []
  }
 ],
 "rules": [
  {
   "id": "774.13-branch-is-not-asked",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkResumedReviewHeadIT",
   "expect": [
    "WorkResumedReviewHeadIT.aBranchThatMovedDuringTheWaitIsHandedOverAndNotReviewedAtTheOldHead",
    "WorkResumedReviewHeadIT.aBranchThatCannotBeReadStartsNoRoundAndIsReadAgainAfterAPause"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkContinuedReview.java",
     "        if (headMoved(item)) return 0;\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "774.24-no-pause-between-reads",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkResumedReviewHeadIT",
   "expect": [
    "WorkResumedReviewHeadIT.aBranchThatCannotBeReadStartsNoRoundAndIsReadAgainAfterAPause"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkContinuedReview.java",
     "if (paused(item) || ",
     "if ("
    ]
   ],
   "param": []
  },
  {
   "id": "774.25-asks-for-an-ended-pull-request",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkResumedReviewHeadIT",
   "expect": [
    "WorkResumedReviewHeadIT.aPullRequestThatIsNotOpenAsksTheForgeNothing"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkContinuedReview.java",
     "if (paused(item) || !startable(target, statuses.now(item))) return 0;",
     "if (paused(item)) return 0;"
    ]
   ],
   "param": []
  },
  {
   "id": "774.16-short-form-approves-no-land",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkContinuedLandCommandIT",
   "expect": [
    "WorkContinuedLandCommandIT.theShortFormStillApprovesALandNobodyTookOver"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkTicketCommands.java",
     " && WorkContinuedLand.mustName(store.history(comment.id()))",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "774.34-unverified-head-needs-no-name",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkContinuedLandCommandIT",
   "expect": [
    "WorkContinuedLandCommandIT.theApprovalOfAPersonsCommitMustNameItToo"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkContinuedLand.java",
     "return continued(history) || !WorkLandReads.verified((WorkItemEvent) history.getLast().payload());",
     "return continued(history);"
    ]
   ],
   "param": []
  },
  {
   "id": "774.35-continued-land-needs-no-name",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkContinuedLandCommandIT",
   "expect": [
    "WorkContinuedLandCommandIT.theApprovalMustNameTheDecision"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkContinuedLand.java",
     "return continued(history) || !WorkLandReads",
     "return !WorkLandReads"
    ]
   ],
   "param": []
  },
  {
   "id": "774.43-accepted-is-not-verified",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewCheckLoopIT",
   "expect": [
    "WorkReviewCheckLoopIT.anAcceptedBuildOfTheFactoryLandsWithoutChecksOfTheForge"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkLandReads.java",
     "execution != null && execution.deliverable()",
     "execution != null && execution.verification() != null && execution.verification().passed()"
    ]
   ],
   "param": []
  },
  {
   "id": "774.44-acceptance-moves-to-another-head",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewCheckLoopIT",
   "expect": [
    "WorkReviewCheckLoopIT.theAcceptanceDoesNotMoveToAPersonsCommit"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkResumeDecision.java",
     "same ? prior.acceptance() : null",
     "prior.acceptance()"
    ]
   ],
   "param": []
  }
 ]
};

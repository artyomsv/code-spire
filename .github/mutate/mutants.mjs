export const G={
 "request": [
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
     "        if (!begun && paused(item)) return false;\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "774.53-reads-the-branch-without-the-claim",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT",
   "expect": [
    "WorkReviewerRequestIT.aTryOfAnotherInstanceIsLeftAloneAndTheNextOwnerReadsTheBranch"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkContinuedReview.java",
     "if (!begun && paused(item)) return false;",
     "if (!begun && (paused(item) || !stillThere(item))) return false;"
    ]
   ],
   "param": []
  },
  {
   "id": "774.54-asks-after-a-no",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT",
   "expect": [
    "WorkReviewerRequestIT.theLastLookIsMadeUnderTheClaimAndANoGivesItBack",
    "WorkReviewerRequestIT.aBranchThatMovedBeforeTheNextRequestIsHandedOver"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkReviewerRequests.java",
     "if (stillWanted.getAsBoolean()) outcome = request(item);",
     "stillWanted.getAsBoolean();\n            outcome = request(item);"
    ]
   ],
   "param": []
  }
 ],
 "round": [
  {
   "id": "774.51-round-does-not-check-what-was-seen",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkResumedReviewHeadIT",
   "expect": [
    "WorkResumedReviewHeadIT.aPushAdmittedJustBeforeTheForcedRoundKeepsItsReview"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ReviewRerunService.java",
     "new RecordCommand.ContinueReview(head, trigger, seen.round(), seen.currentCommit())",
     "new RecordCommand.RequestReview(head, trigger, true)"
    ]
   ],
   "param": []
  },
  {
   "id": "774.52-does-not-wait-for-a-registration",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkResumedReviewHeadIT",
   "expect": [
    "WorkResumedReviewHeadIT.aRegistrationThatIsHalfDoneIsWaitedFor"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkContinuedReview.java",
     "        if (registering(target, seen)) return 0;\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "774.55-row-with-no-commit-is-registered",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkResumedReviewHeadIT",
   "expect": [
    "WorkResumedReviewHeadIT.aRegistrationThatIsHalfDoneIsWaitedFor"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkContinuedReview.java",
     "reviews.commitOf(target.review()).orElse(\"\").isBlank()",
     "reviews.commitOf(target.review()).isEmpty()"
    ]
   ],
   "param": []
  }
 ],
 "quick": [
  {
   "id": "774.contract",
   "tests": ":spire-contract:test --rerun",
   "edits": []
  },
  {
   "id": "774.49-another-round-is-accepted",
   "tests": ":spire-contract:test --rerun --tests *.ReviewLifecycleContinueTest",
   "expect": [
    "ReviewLifecycleContinueTest.anotherRoundOrAnotherCommitIsLeftAlone"
   ],
   "edits": [
    [
     "spire-contract/src/main/java/dev/codespire/contract/lifecycle/ReviewLifecycle.java",
     "boolean unchanged = state.round() == c.seenRound() && ",
     "boolean unchanged = "
    ]
   ],
   "param": []
  },
  {
   "id": "774.50-another-commit-is-accepted",
   "tests": ":spire-contract:test --rerun --tests *.ReviewLifecycleContinueTest",
   "expect": [
    "ReviewLifecycleContinueTest.anotherRoundOrAnotherCommitIsLeftAlone"
   ],
   "edits": [
    [
     "spire-contract/src/main/java/dev/codespire/contract/lifecycle/ReviewLifecycle.java",
     "state.round() == c.seenRound() && Objects.equals(state.currentCommit(), c.seenCommit())",
     "state.round() == c.seenRound()"
    ]
   ],
   "param": []
  },
  {
   "id": "774.48-no-words-for-the-refusal",
   "tests": "set -o pipefail; cd spire-ui && NO_COLOR=1 npx vitest run src/components/work-items/landProofReasons.test.ts --reporter=verbose 2>&1 | sed -E 's/^ *✓/PASS/; s/^ *×/FAIL/'",
   "expect": [
    "says that the reviewer is asked again: reviewer_not_added"
   ],
   "edits": [
    [
     "spire-ui/src/components/work-items/workReasons.ts",
     "  reviewer_not_added: 'The forge took the request but did not add the reviewer. The user name of the reviewer account is unknown there, or it cannot review in this repository. Check the name in Settings → Accounts and its access. After a new name on the forge, enter the token of the account again. The factory asks again after 10 minutes. ' + REQUEST_IS_NO_START,\n",
     ""
    ]
   ],
   "param": []
  }
 ]
};

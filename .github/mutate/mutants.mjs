export const G={
 "land": [
  {
   "id": "774.1b-any-ended-check-is-a-success",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkResumeDeliveredIT",
   "expect": [
    "WorkResumeDeliveredIT.continuedLandAtAHumanHeadRequiresNewReviewAndPassingChecks"
   ],
   "edits": [
    [
     "spire-contract/src/main/java/dev/codespire/contract/port/PullRequestLander.java",
     "done > inconclusive",
     "done > 0"
    ]
   ],
   "param": []
  },
  {
   "id": "774.29-row-decides-for-every-round",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkResumeDeliveredIT",
   "expect": [
    "WorkResumeDeliveredIT.failedNotificationCannotHideTheCompletedForcedRound"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkReviewerRequests.java",
     "minimumRound > 0 ? postedSince(item, minimumRound) : reviewPostedForHead(c, item)",
     "reviewPostedForHead(c, item)"
    ]
   ],
   "param": []
  },
  {
   "id": "774.3-approval-needs-no-proof",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkUnverifiedLandIT",
   "expect": [
    "WorkUnverifiedLandIT.theApprovalNeedsACheckThatSucceeded"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkLandReads.java",
     "return current && settled && !proven(item, pr) ? \"land_checks_required\" : null;",
     "return null;"
    ]
   ],
   "param": []
  },
  {
   "id": "774.4-running-checks-count-as-settled",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkUnverifiedLandIT",
   "expect": [
    "WorkUnverifiedLandIT.anApprovalMayComeWhileTheChecksRunAndTheMergeWaits",
    "WorkUnverifiedLandIT.aFailedCheckStillAsksForARepair"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkLandReads.java",
     "boolean settled = pr.checks() == null || pr.checks().state() == PullRequestLander.Checks.PASSED;",
     "boolean settled = true;"
    ]
   ],
   "param": []
  },
  {
   "id": "774.5-merge-needs-no-proof",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkUnverifiedLandIT",
   "expect": [
    "WorkUnverifiedLandIT.aSuccessThatIsGoneAtTheMergeHoldsItAndHandsOverAtTheEnd",
    "WorkUnverifiedLandIT.anApprovalMayComeWhileTheChecksRunAndTheMergeWaits"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkLandReads.java",
     "return next instanceof Next.Merge && !proven(item, pr) ? new Next.Wait() : next;",
     "return next;"
    ]
   ],
   "param": []
  },
  {
   "id": "774.6-unreadable-is-no-failure",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkUnverifiedLandIT",
   "expect": [
    "WorkUnverifiedLandIT.anUnreadablePullRequestLeavesTheDecisionOpen"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkLandReads.java",
     "        if (pr == null) return \"land_read_failed\";\n        // The sweep",
     "        if (pr == null) return null;\n        // The sweep"
    ]
   ],
   "param": []
  },
  {
   "id": "774.7-ordinary-land-is-not-asked",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkUnverifiedLandIT",
   "expect": [
    "WorkUnverifiedLandIT.theApprovalNeedsACheckThatSucceeded"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkGateAnswers.java",
     "if (!continued && WorkLandReads.verified(current)) return null;",
     "if (!continued) return null;"
    ]
   ],
   "param": []
  },
  {
   "id": "774.22-answer-asks-every-land-for-its-owner",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkUnverifiedLandIT",
   "expect": [
    "WorkUnverifiedLandIT.afterAFailedLandFixTheRetriedLandCanBeApproved",
    "WorkUnverifiedLandIT.afterAFailedReviewFixACleanReviewCanBeLanded"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkGateAnswers.java",
     "if (continued && !WorkLandReads.owned(",
     "if (!WorkLandReads.owned("
    ]
   ],
   "param": []
  },
  {
   "id": "774.23-read-asks-every-land-for-its-owner",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkUnverifiedLandIT",
   "expect": [
    "WorkUnverifiedLandIT.afterAFailedLandFixTheRetriedLandCanBeApproved",
    "WorkUnverifiedLandIT.afterAFailedReviewFixACleanReviewCanBeLanded"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkLandReads.java",
     "continued ? !owned(item, source) : execution == null || execution.pullRequest() == null",
     "!owned(item, source)"
    ]
   ],
   "param": []
  }
 ],
 "review": [
  {
   "id": "774.8-refusal-has-no-pause",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT --tests *.WorkReviewIT --tests *.WorkResumedReviewHeadIT",
   "expect": [
    "WorkReviewerRequestIT.aRefusalIsShownAndAskedAgainUntilTheForgeAccepts"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkReviewerRequests.java",
     "outcome=? OR created_at > now() - make_interval(mins => ?) AS settled",
     "outcome=? AS settled"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkReviewerRequests.java",
     "            ps.setInt(2, REFUSAL_MINUTES);\n            ps.setString(3, item.workItemId());\n            ps.setString(4, CHANNEL);\n            ps.setString(5, delivery(item));\n",
     "            ps.setString(2, item.workItemId());\n            ps.setString(3, CHANNEL);\n            ps.setString(4, delivery(item));\n"
    ]
   ],
   "param": []
  },
  {
   "id": "774.9-any-receipt-settles",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT --tests *.WorkReviewIT --tests *.WorkResumedReviewHeadIT",
   "expect": [
    "WorkReviewerRequestIT.aRefusalIsShownAndAskedAgainUntilTheForgeAccepts",
    "WorkReviewerRequestIT.aRefusalAfterContinueIsAskedAgainToo"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkReviewerRequests.java",
     ".filter(Receipt::settled)",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "774.10-refusal-keeps-its-first-time",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT --tests *.WorkReviewIT --tests *.WorkResumedReviewHeadIT",
   "expect": [
    "WorkReviewerRequestIT.aRefusalIsShownAndAskedAgainUntilTheForgeAccepts"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkReviewerRequests.java",
     ", created_at=now()",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "774.11-wait-does-not-name-the-refusal",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT --tests *.WorkReviewIT --tests *.WorkResumedReviewHeadIT",
   "expect": [
    "WorkReviewIT.aRefusedRequestIsAReceiptAndTheReasonOfTheWait"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkReview.java",
     "return known?observed.reason():requests.refusal(item).orElse(observed.reason());",
     "return observed.reason();"
    ]
   ],
   "param": []
  },
  {
   "id": "774.12-refusal-hides-a-started-review",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT --tests *.WorkReviewIT --tests *.WorkResumedReviewHeadIT",
   "expect": [
    "WorkReviewerRequestIT.aReviewThatStartedAnywayHidesTheRefusal"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkReview.java",
     "boolean known=observed.review()!=null && !\"review_head_not_observed\".equals(observed.reason());",
     "boolean known=false;"
    ]
   ],
   "param": []
  },
  {
   "id": "774.13-branch-is-not-asked",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT --tests *.WorkReviewIT --tests *.WorkResumedReviewHeadIT",
   "expect": [
    "WorkResumedReviewHeadIT.aBranchThatMovedDuringTheWaitIsHandedOverAndNotReviewedAtTheOldHead",
    "WorkResumedReviewHeadIT.aBranchThatCannotBeReadStartsNoRoundAndIsReadAgainAfterAPause"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkContinuedReview.java",
     "                if (headMoved(item)) return 0;\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "774.24-no-pause-between-reads",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT --tests *.WorkReviewIT --tests *.WorkResumedReviewHeadIT",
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
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT --tests *.WorkReviewIT --tests *.WorkResumedReviewHeadIT",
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
   "id": "774.26-ignores-a-push-after-the-read",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT --tests *.WorkReviewIT --tests *.WorkResumedReviewHeadIT",
   "expect": [
    "WorkResumedReviewHeadIT.aPushThatWasRegisteredAfterTheReadStartsNoRoundAtTheOldHead"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkContinuedReview.java",
     "        if (now.round() != seen.round() || !Objects.equals(now.currentCommit(), seen.currentCommit())) {\n            nextRead.remove(item.progress().attemptId());\n            return 0;\n        }\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "774.27-pause-stays-after-a-push",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT --tests *.WorkReviewIT --tests *.WorkResumedReviewHeadIT",
   "expect": [
    "WorkResumedReviewHeadIT.aPushThatWasRegisteredAfterTheReadStartsNoRoundAtTheOldHead"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkContinuedReview.java",
     "        if (now.round() != seen.round() || !Objects.equals(now.currentCommit(), seen.currentCommit())) {\n            nextRead.remove(item.progress().attemptId());\n            return 0;\n        }\n",
     "        if (now.round() != seen.round() || !Objects.equals(now.currentCommit(), seen.currentCommit())) {\n            return 0;\n        }\n"
    ]
   ],
   "param": []
  },
  {
   "id": "774.28-asks-after-the-post",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT --tests *.WorkReviewIT --tests *.WorkResumedReviewHeadIT",
   "expect": [
    "WorkReviewerRequestIT.nobodyIsAskedAfterTheRoundOfContinueWasPosted"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkReviewerRequests.java",
     "minimumRound > 0 ? postedSince(item, minimumRound) :",
     "minimumRound > 0 ? false :"
    ]
   ],
   "param": []
  }
 ],
 "resume": [
  {
   "id": "774.14-short-form-approves-any-land",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkContinuedLandCommandIT --tests *.WorkCommandRepliesTest",
   "expect": [
    "WorkContinuedLandCommandIT.theApprovalMustNameTheDecision"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkTicketCommands.java",
     "        if (approve && \"land\".equals(gate.phase()) && WorkContinuedLand.continued(store.history(comment.id())))\n            return Bound.refused(LAND_MUST_NAME);\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "774.15-short-rejection-is-refused",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkContinuedLandCommandIT --tests *.WorkCommandRepliesTest",
   "expect": [
    "WorkContinuedLandCommandIT.aShortRejectionStillStops"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkTicketCommands.java",
     "if (approve && \"land\".equals",
     "if (\"land\".equals"
    ]
   ],
   "param": []
  },
  {
   "id": "774.16-short-form-approves-no-land",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkContinuedLandCommandIT --tests *.WorkCommandRepliesTest",
   "expect": [
    "WorkContinuedLandCommandIT.theShortFormStillApprovesALandNobodyTookOver"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkTicketCommands.java",
     " && WorkContinuedLand.continued(store.history(comment.id()))",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "774.17-short-form-is-offered-for-a-land",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkContinuedLandCommandIT --tests *.WorkCommandRepliesTest",
   "expect": [
    "WorkCommandRepliesTest.theShortFormIsNotOfferedForALand"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkGateCommand.java",
     "        if (\"land\".equals(gate.phase())) return \"\";\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "774.30-no-words-for-the-checks",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkContinuedLandCommandIT --tests *.WorkCommandRepliesTest",
   "expect": [
    "WorkCommandRepliesTest.aMergeWithoutAProofSaysWhatIsMissing"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkCommandReplies.java",
     "            case \"land_checks_required\" -> \"The checks do not allow this merge yet. Every check must have ended without a failure. For a\"\n                    + \" commit that the factory did not verify, at least one must have succeeded; skipped and neutral checks do not count.\"\n                    + \" If the repository has no checks, merge the pull request by hand. The decision stays open: comment again after the\"\n                    + \" checks succeeded.\";\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "774.18-no-restart-in-verify",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkResumeVerifyIT --tests *.WorkResumeBuildIT",
   "expect": [
    "WorkResumeVerifyIT.goingBackToThePlanDropsTheRunningCheckAndKeepsItsTime",
    "WorkResumeVerifyIT.startingOverFromAFailedCheckWritesTheSpecificationAgain"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkPlanRestart.java",
     "List.of(\"build\", \"verify\")",
     "List.of(\"build\")"
    ]
   ],
   "param": []
  },
  {
   "id": "774.19-restart-in-deliver",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkResumeVerifyIT --tests *.WorkResumeBuildIT",
   "expect": [
    "WorkResumeVerifyIT.anItemInDeliverStillHasNoRestart"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkPlanRestart.java",
     "List.of(\"build\", \"verify\")",
     "List.of(\"build\", \"verify\", \"deliver\")"
    ]
   ],
   "param": []
  },
  {
   "id": "774.20-superseded-check-counts",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkResumeVerifyIT --tests *.WorkResumeBuildIT",
   "expect": [
    "WorkResumeVerifyIT.goingBackToThePlanDropsTheRunningCheckAndKeepsItsTime"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkPhaseProgression.java",
     "\n                || \"superseded\".equals(item.progress().attemptState());",
     ";"
    ]
   ],
   "param": []
  },
  {
   "id": "774.21-empty-step-is-not-committed",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkResumeVerifyIT --tests *.WorkResumeBuildIT",
   "expect": [
    "WorkResumeBuildIT.takeoverBeforeAnEmptyStepIsAcknowledgedKeepsItsBundle"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkStepTransitions.java",
     "item.steps().completed().stream().map(",
     "item.steps().completed().stream().filter(step -> !step.empty()).map("
    ]
   ],
   "param": []
  }
 ],
 "quick": [
  {
   "id": "774.types",
   "tests": "set -o pipefail; cd spire-ui && npx tsc --noEmit 2>&1 | sed 's/^/FAIL /' && echo PASS tsc",
   "edits": []
  },
  {
   "id": "774.screens",
   "tests": "set -o pipefail; cd spire-ui && NO_COLOR=1 npx vitest run src/components/work-items --reporter=verbose 2>&1 | sed -E 's/^ *✓/PASS/; s/^ *×/FAIL/'",
   "edits": []
  },
  {
   "id": "774.1a-any-ended-check-is-a-success",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubCheckReductionTest",
   "expect": [
    "GitHubCheckReductionTest.onlyNeutralAndSkippedChecksPassWithoutASuccess"
   ],
   "edits": [
    [
     "spire-contract/src/main/java/dev/codespire/contract/port/PullRequestLander.java",
     "done > inconclusive",
     "done > 0"
    ]
   ],
   "param": []
  },
  {
   "id": "774.2-skipped-is-not-counted",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubCheckReductionTest",
   "expect": [
    "GitHubCheckReductionTest.neutralAndSkippedPass"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubCheckReduction.java",
     "            if (entry == Checks.PASSED && inconclusive(run)) inconclusive++;\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "774.31-short-form-on-the-land-screen",
   "tests": "set -o pipefail; cd spire-ui && NO_COLOR=1 npx vitest run src/components/work-items/DecisionPanel.land.test.tsx src/components/work-items/landProofReasons.test.ts --reporter=verbose 2>&1 | sed -E 's/^ *✓/PASS/; s/^ *×/FAIL/'",
   "expect": [
    "asks for the complete command to approve a merge"
   ],
   "edits": [
    [
     "spire-ui/src/components/work-items/DecisionEvidence.tsx",
     "return phase === 'land'",
     "return false"
    ]
   ],
   "param": []
  },
  {
   "id": "774.32-short-form-on-no-screen",
   "tests": "set -o pipefail; cd spire-ui && NO_COLOR=1 npx vitest run src/components/work-items/DecisionPanel.land.test.tsx src/components/work-items/landProofReasons.test.ts --reporter=verbose 2>&1 | sed -E 's/^ *✓/PASS/; s/^ *×/FAIL/'",
   "expect": [
    "still offers the short form for another decision"
   ],
   "edits": [
    [
     "spire-ui/src/components/work-items/DecisionEvidence.tsx",
     "return phase === 'land'",
     "return true"
    ]
   ],
   "param": []
  },
  {
   "id": "774.33-does-not-say-what-starts-a-review",
   "tests": "set -o pipefail; cd spire-ui && NO_COLOR=1 npx vitest run src/components/work-items/DecisionPanel.land.test.tsx src/components/work-items/landProofReasons.test.ts --reporter=verbose 2>&1 | sed -E 's/^ *✓/PASS/; s/^ *×/FAIL/'",
   "expect": [
    "says that the reviewer is asked again"
   ],
   "edits": [
    [
     "spire-ui/src/components/work-items/workReasons.ts",
     "const REQUEST_IS_NO_START = `The request does not start the review: the webhook of the pull request does. ${NO_REVIEW_STARTS}`;",
     "const REQUEST_IS_NO_START = '';"
    ]
   ],
   "param": []
  }
 ]
};

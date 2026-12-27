export const G={
 "close": [
  {
   "id": "778.1-never-late",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "PullRequestCloseTest.aFoundCloseOlderThanTheLastReportEndsNothing"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "return closed.found() != null && closed.found().lastReport() != reads.find(reviewIdOf(closed))\n                .map(PullRequestCloseReads.Row::lastReport).orElse(NO_REVIEW);",
     "return false;"
    ]
   ],
   "param": []
  },
  {
   "id": "778.7-no-round-lock",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "PullRequestCloseTest.aCloseEndsTheReviewInThisOrder"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "        rounds.holding(reviewId, () -> {\n            end(reviewId, closed);\n            return null;\n        });\n",
     "        end(reviewId, closed);\n"
    ]
   ],
   "param": []
  },
  {
   "id": "778.8-unknown-is-a-close",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "FoundPullRequestClosesTest.onlyAMergeOrACloseIsAnEnd",
    "ClosedPullRequestCheckTest.aMissingOneThatIsNotEndedStays",
    "ChecksWaitClosedTest.anUnknownStateOfThePullRequestSendsNothing"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/FoundPullRequestCloses.java",
     "case CLOSED -> Optional",
     "case CLOSED, UNKNOWN -> Optional"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/FoundPullRequestCloses.java",
     "case OPEN, UNKNOWN ->",
     "case OPEN ->"
    ]
   ],
   "param": []
  },
  {
   "id": "778.32a-answering-mark-stays",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "PullRequestCloseTest.aCloseEndsTheReviewInThisOrder"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "        projection.setAnswering(reviewId, false);\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.32b-no-history-line",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "PullRequestCloseTest.aCloseEndsTheReviewInThisOrder"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "        if (!endedBefore) projection.appendEvent(reviewId, \"integration\", PullRequestCloseReads.CLOSE, wordsOf(closed));\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.33-stops-the-runs-before-the-state",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "PullRequestCloseTest.aCloseEndsTheReviewInThisOrder"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "        reviewRuns.close(reviewId);\n",
     ""
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "        projection.setPrState(reviewId, state);\n",
     "        reviewRuns.close(reviewId);\n        projection.setPrState(reviewId, state);\n"
    ]
   ],
   "param": []
  },
  {
   "id": "778.54-webhook-close-can-be-late",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "PullRequestCloseTest.aWebhooksCloseIsNeverLate"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "closed.found() != null && closed.found().lastReport() !=",
     "(closed.found() == null ? 0 : closed.found().lastReport()) !="
    ]
   ],
   "param": []
  },
  {
   "id": "778.55-no-row-counts-as-no-report",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "PullRequestCloseTest.aFoundCloseOfAReviewWithNoRowEndsNothing"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "NO_REVIEW = -1;",
     "NO_REVIEW = 0;"
    ]
   ],
   "param": []
  },
  {
   "id": "778.56-ends-an-ended-one-again",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "PullRequestCloseTest.aCloseOfAnEndedReviewDoesNothing"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "        if (endedBefore && !cancelled) return;\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.57-leaves-a-cancelled-run-half-ended",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "PullRequestCloseTest.aRunOfAnEndedReviewIsStillEnded"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "        if (endedBefore && !cancelled) return;\n",
     "        if (endedBefore) return;\n"
    ]
   ],
   "param": []
  },
  {
   "id": "778.58-second-history-line",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "PullRequestCloseTest.aRunOfAnEndedReviewIsStillEnded"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "        if (!endedBefore) projection.appendEvent(reviewId, \"integration\", PullRequestCloseReads.CLOSE, wordsOf(closed));\n",
     "        projection.appendEvent(reviewId, \"integration\", PullRequestCloseReads.CLOSE, wordsOf(closed));\n"
    ]
   ],
   "param": []
  },
  {
   "id": "778.59-line-before-the-runs-stop",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "PullRequestCloseTest.aCloseEndsTheReviewInThisOrder",
    "PullRequestCloseTest.aHalfDoneCloseIsFinishedByItsRedelivery"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "        if (!endedBefore) projection.appendEvent(reviewId, \"integration\", PullRequestCloseReads.CLOSE, wordsOf(closed));\n",
     ""
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "        reviewRuns.close(reviewId);\n",
     "        if (!endedBefore) projection.appendEvent(reviewId, \"integration\", PullRequestCloseReads.CLOSE, wordsOf(closed));\n        reviewRuns.close(reviewId);\n"
    ]
   ],
   "param": []
  },
  {
   "id": "778.60-cancel-is-not-published-again",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "PullRequestCloseTest.aCancelThatNobodyHeardIsPublishedAgain"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "        if (!cancelled && before.filter(PullRequestCloseReads.Row::showsCancelled).isEmpty()) {\n            lifecycle.publishCancelAgain(reviewId, closed.reason().name());\n        }\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.61-published-again-when-heard",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "PullRequestCloseTest.aHalfDoneCloseIsFinishedByItsRedelivery"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "if (!cancelled && before.filter(PullRequestCloseReads.Row::showsCancelled).isEmpty()) {",
     "if (!cancelled) {"
    ]
   ],
   "param": []
  },
  {
   "id": "778.62-does-not-say-how",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "PullRequestCloseTest.aFoundCloseSaysHowItWasFound"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "words + \", \" + closed.found().how()",
     "words"
    ]
   ],
   "param": []
  }
 ],
 "check": [
  {
   "id": "778.9-cut-list-counts-as-complete",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ClosedPullRequestCheckTest.aListCutShortReadsAndClosesNothing"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "return switch (open.answer()) {",
     "return switch (open.answer() == OpenPullRequests.Answer.CUT_SHORT ? OpenPullRequests.Answer.COMPLETE : open.answer()) {"
    ]
   ],
   "param": []
  },
  {
   "id": "778.10-unsupported-counts-as-complete",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ClosedPullRequestCheckTest.aForgeThatCannotListIsLeftAlone"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "return switch (open.answer()) {",
     "return switch (open.answer() == OpenPullRequests.Answer.UNSUPPORTED ? OpenPullRequests.Answer.COMPLETE : open.answer()) {"
    ]
   ],
   "param": []
  },
  {
   "id": "778.11-failed-list-stops-the-check",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ClosedPullRequestCheckTest.aFailedListClosesNothingAndStopsNoOtherRepository"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "            if (!limitReached(asked, failure, pass.limited())) {",
     "            if (true) throw failure;\n            if (!limitReached(asked, failure, pass.limited())) {"
    ]
   ],
   "param": []
  },
  {
   "id": "778.12-failed-read-stops-the-check",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ClosedPullRequestCheckTest.aFailedReadClosesNothingAndStopsNoOtherReview"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "            if (!limitReached(account, failure, limited)) {",
     "            if (true) throw failure;\n            if (!limitReached(account, failure, limited)) {"
    ]
   ],
   "param": []
  },
  {
   "id": "778.13-missing-means-merged",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ClosedPullRequestCheckTest.aMissingOneThatIsNotEndedStays"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "            Optional<CloseReason> ended = FoundPullRequestCloses.reasonOf(\n                    missing.reader().phaseOf(review.repo(), review.prId()));\n",
     "            Optional<CloseReason> ended = Optional.of(CloseReason.MERGED);\n"
    ]
   ],
   "param": []
  },
  {
   "id": "778.14-check-looks-after-the-read",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ClosedPullRequestCheckTest.aReviewMissingFromTheListIsReadAloneAndClosed"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "            FoundPullRequestCloses.Asked asked = closes.before(review.repositoryId(), review.reviewId());\n            Optional<CloseReason> ended = FoundPullRequestCloses.reasonOf(\n                    missing.reader().phaseOf(review.repo(), review.prId()));\n",
     "            Optional<CloseReason> ended = FoundPullRequestCloses.reasonOf(\n                    missing.reader().phaseOf(review.repo(), review.prId()));\n            FoundPullRequestCloses.Asked asked = closes.before(review.repositoryId(), review.reviewId());\n"
    ]
   ],
   "param": []
  },
  {
   "id": "778.15-cursor-does-not-move",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ClosedPullRequestCheckTest.oneCheckReadsABoundedNumberAndTheNextGoesOnAfterThem"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "            if (!limited.contains(account)) cursors.put(account, one.reviewId());\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.16-no-bound",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ClosedPullRequestCheckTest.oneCheckReadsABoundedNumberAndTheNextGoesOnAfterThem"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "if (read == READS || limited",
     "if (limited"
    ]
   ],
   "param": []
  },
  {
   "id": "778.47-cursor-passes-a-refused-review",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ClosedPullRequestCheckTest.theNextCheckBeginsWithTheReviewThatALimitKeptBack"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "            if (!limited.contains(account)) cursors.put(account, one.reviewId());\n",
     "            cursors.put(account, one.reviewId());\n"
    ]
   ],
   "param": []
  },
  {
   "id": "778.48-failed-read-holds-the-cursor",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ClosedPullRequestCheckTest.theNextCheckPassesOverAReviewThatFailed"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "        int read = 0;\n",
     "        int read = 0;\n        boolean held = false;\n"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "            readAlone(account, one, limited);\n            if (!limited.contains(account)) cursors.put(account, one.reviewId());\n",
     "            held |= !readAlone(account, one, limited);\n            if (!held && !limited.contains(account)) cursors.put(account, one.reviewId());\n"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "private void readAlone(",
     "private boolean readAlone("
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "ended.orElseThrow(), FOUND);\n",
     "ended.orElseThrow(), FOUND);\n            return true;\n"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "                        review.reviewId(), ChecksReader.reasonOf(failure));\n            }\n        }\n    }\n",
     "                        review.reviewId(), ChecksReader.reasonOf(failure));\n            }\n            return false;\n        }\n    }\n"
    ]
   ],
   "param": []
  },
  {
   "id": "778.49-reads-with-a-limited-account",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ClosedPullRequestCheckTest.theNextCheckBeginsWithTheReviewThatALimitKeptBack"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "if (read == READS || limited.contains(account)) break;",
     "if (read == READS) break;"
    ]
   ],
   "param": []
  },
  {
   "id": "778.50-lists-with-a-limited-account",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ClosedPullRequestCheckTest.aLimitedAccountIsAskedForNoMoreLists"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     " || pass.limited().contains(account.orElseThrow().id())",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.74-one-cursor-for-all-accounts",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ClosedPullRequestCheckTest.eachAccountIsReadOnItsOwn"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "cursors.put(account,",
     "cursors.put(new UUID(0, 0),"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "cursors.getOrDefault(account,",
     "cursors.getOrDefault(new UUID(0, 0),"
    ]
   ],
   "param": []
  },
  {
   "id": "778.75-one-limit-for-all-accounts",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ClosedPullRequestCheckTest.eachAccountIsReadOnItsOwn"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "    void check() {\n",
     "    void check() {\n        total = 0;\n"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "    private void readNext(",
     "    private int total;\n\n    private void readNext("
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "if (read == READS ||",
     "if (total == READS ||"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "            read++;\n",
     "            read++;\n            total++;\n"
    ]
   ],
   "param": []
  },
  {
   "id": "778.65a-any-cancel-is-published-again",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ReviewLifecyclePublishAgainTest.nothingElseIsPublishedAgain"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/lifecycle/ReviewLifecycleService.java",
     "if (last.payload() instanceof DomainEvent.ReviewCancelled cancelled && reason.equals(cancelled.reason())) {",
     "if (last.payload() instanceof DomainEvent.ReviewCancelled) {"
    ]
   ],
   "param": []
  },
  {
   "id": "778.65b-any-last-event-is-published-again",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ReviewLifecyclePublishAgainTest.nothingElseIsPublishedAgain"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/lifecycle/ReviewLifecycleService.java",
     "if (last.payload() instanceof DomainEvent.ReviewCancelled cancelled && reason.equals(cancelled.reason())) {",
     "if (true) {"
    ]
   ],
   "param": []
  },
  {
   "id": "778.66-publishes-nothing",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ReviewLifecyclePublishAgainTest.theStoredCancelIsPublishedAgain"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/lifecycle/ReviewLifecycleService.java",
     "            publish(last);\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.67-late-close-ends-a-work-item",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "RepositoryIngressFoundCloseTest.aLateCloseDoesNot"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/repository/RepositoryIngressConsumer.java",
     "\n                    && !closes.isLate(closed)",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.68-close-does-not-say-it-was-found",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "FoundPullRequestClosesTest.theCloseIsSentAsTheReviewersDelivery"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/FoundPullRequestCloses.java",
     "new FoundClose(asked.lastReport(), how)",
     "null"
    ]
   ],
   "param": []
  },
  {
   "id": "778.69a-id-without-the-report",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "FoundPullRequestClosesTest.aRepeatHasTheSameIdAndANewReportAnother"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/FoundPullRequestCloses.java",
     "\":\" + asked.lastReport() + \":\" + reason",
     "\":\" + reason"
    ]
   ],
   "param": []
  },
  {
   "id": "778.69b-random-id",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "FoundPullRequestClosesTest.aRepeatHasTheSameIdAndANewReportAnother"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/FoundPullRequestCloses.java",
     "return \"found-close:\" + asked.reviewId() + \":\" + asked.lastReport() + \":\" + reason;",
     "return UUID.randomUUID().toString();"
    ]
   ],
   "param": []
  },
  {
   "id": "778.70-no-test-for-the-repository",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "FoundPullRequestClosesTest.aRepositoryThatIsGoneSendsNothing"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/FoundPullRequestCloses.java",
     "if (repository.isEmpty()) {",
     "if (false) {"
    ]
   ],
   "param": []
  }
 ],
 "wait": [
  {
   "id": "778.19-wait-ignores-the-end",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ChecksWaitClosedTest.aMergedPullRequestSendsItsCloseAndStartsNoRun"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitResolver.java",
     "        if (end.isPresent()) {\n            ended.put(wait.reviewId(), wait.run());\n            closes.send(asked, end.orElseThrow(), FOUND);\n            return;\n        }\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.20-unreadable-read-is-an-end",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ChecksWaitClosedTest.anUnreadableReadSendsNothing"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitResolver.java",
     "return verdict.kind() == ChecksVerdict.Kind.UNREADABLE ? Optional.empty()\n                : FoundPullRequestCloses.reasonOf(verdict.phase());",
     "return FoundPullRequestCloses.reasonOf(verdict.phase());"
    ]
   ],
   "param": []
  },
  {
   "id": "778.22-wait-looks-after-the-read",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ChecksWaitClosedTest.theCloseCarriesTheReportFromBeforeTheRead"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitResolver.java",
     "        FoundPullRequestCloses.Asked asked = closes.before(wait.repositoryId(), wait.reviewId());\n",
     ""
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitResolver.java",
     "        ChecksVerdict verdict = reader.read(wait);\n        Optional<CloseReason> end",
     "        ChecksVerdict verdict = reader.read(wait);\n        FoundPullRequestCloses.Asked asked = closes.before(wait.repositoryId(), wait.reviewId());\n        Optional<CloseReason> end"
    ]
   ],
   "param": []
  },
  {
   "id": "778.23-verdict-without-the-phase",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ChecksWaitDecisionTest.aClosedOrMergedPullRequestsVerdictSaysSo"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksVerdict.java",
     "return verdict.in(PullRequestPhase.of(pullRequest.state(), pullRequest.merged()));",
     "return verdict;"
    ]
   ],
   "param": []
  },
  {
   "id": "778.71-drops-the-wait-after-the-send",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ChecksWaitClosedTest.theNextReadSendsTheCloseAgain"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitResolver.java",
     "            closes.send(asked, end.orElseThrow(), FOUND);\n",
     "            closes.send(asked, end.orElseThrow(), FOUND);\n            drop(wait);\n"
    ]
   ],
   "param": []
  },
  {
   "id": "778.72-timeout-starts-an-ended-one",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ChecksWaitClosedTest.theTimeoutStartsNoWaitWhosePullRequestEnded"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitResolver.java",
     "if (wait.run().equals(ended.get(wait.reviewId()))) {",
     "if (false) {"
    ]
   ],
   "param": []
  },
  {
   "id": "778.73-mark-stays",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ChecksWaitClosedTest.aReopenedPullRequestStartsOnTheTimeout"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitResolver.java",
     "        if (verdict.kind() != ChecksVerdict.Kind.UNREADABLE) ended.remove(wait.reviewId());\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.25a-list-is-not-forwarded",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ProviderClientsUsageTest.theCloseChecksReadsReachTheForgeAndAreCounted"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/provider/ReadOnlyLander.java",
     "    @Override\n    public OpenPullRequests openPullRequests(RepoRef repo) {\n        return lander.openPullRequests(repo);\n    }\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.25b-phase-is-not-forwarded",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ProviderClientsUsageTest.theCloseChecksReadsReachTheForgeAndAreCounted"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/provider/ReadOnlyLander.java",
     "    @Override\n    public PullRequestPhase phaseOf(RepoRef repo, long pullRequest) {\n        return lander.phaseOf(repo, pullRequest);\n    }\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.42-rerun-does-not-ask-again",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ReviewRerunRoundLockTest.aPullRequestThatEndedWhileTheRerunWaitedStartsNoRound"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ReviewRerunService.java",
     "        String reviewId = request.reviewId();\n        refuseUnlessOpen(reviewId);\n",
     "        String reviewId = request.reviewId();\n"
    ]
   ],
   "param": []
  },
  {
   "id": "778.76-clears-before-the-lock",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.FoundPullRequestClosesTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.ReviewLifecyclePublishAgainTest --tests *.RepositoryIngressFoundCloseTest",
   "expect": [
    "ReviewRerunRoundLockTest.aPullRequestThatEndedWhileTheRerunWaitedStartsNoRound"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ReviewRerunService.java",
     "        projection.clearWorkerIdempotency(reviewId);\n",
     ""
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ReviewRerunService.java",
     "        boolean untrusted = targets.isUntrustedReview(reviewId);\n        Optional",
     "        projection.clearWorkerIdempotency(reviewId);\n        boolean untrusted = targets.isUntrustedReview(reviewId);\n        Optional"
    ]
   ],
   "param": []
  },
  {
   "id": "778.17a-lists-ended-ones",
   "tests": ":spire-orchestrator:test --rerun --tests *.PullRequestCloseReadsTest --tests *.AttentionClosedPullRequestTest --tests *.PullRequestCloseTest",
   "expect": [
    "PullRequestCloseReadsTest.anEndedOneAndAnArchivedOneAreNot"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestCloseReads.java",
     "WHERE pr_state = 'OPEN' AND archived_at",
     "WHERE archived_at"
    ]
   ],
   "param": []
  },
  {
   "id": "778.17b-lists-archived-ones",
   "tests": ":spire-orchestrator:test --rerun --tests *.PullRequestCloseReadsTest --tests *.AttentionClosedPullRequestTest --tests *.PullRequestCloseTest",
   "expect": [
    "PullRequestCloseReadsTest.anEndedOneAndAnArchivedOneAreNot"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestCloseReads.java",
     " AND archived_at IS NULL",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.18-every-line-is-a-report",
   "tests": ":spire-orchestrator:test --rerun --tests *.PullRequestCloseReadsTest --tests *.AttentionClosedPullRequestTest --tests *.PullRequestCloseTest",
   "expect": [
    "PullRequestCloseReadsTest.theRowSaysWhereTheLastReportIs"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestCloseReads.java",
     " AND e.type = ?) AS last_report",
     ") AS last_report"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestCloseReads.java",
     "            statement.setString(1, REPORT);\n            statement.setString(2, CLOSE);\n            statement.setString(3, reviewId);\n",
     "            statement.setString(1, CLOSE);\n            statement.setString(2, reviewId);\n"
    ]
   ],
   "param": []
  },
  {
   "id": "778.24-failed-row-of-a-closed-one",
   "tests": ":spire-orchestrator:test --rerun --tests *.PullRequestCloseReadsTest --tests *.AttentionClosedPullRequestTest --tests *.PullRequestCloseTest",
   "expect": [
    "AttentionClosedPullRequestTest.aFailedReviewOnAClosedPrIsNotReported"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/attention/ReviewAttentionRows.java",
     "WHERE lower(status) = 'failed'\n                   AND pr_state = 'OPEN'\n",
     "WHERE lower(status) = 'failed'\n"
    ]
   ],
   "param": [
    "AttentionClosedPullRequestTest.aFailedReviewOnAClosedPrIsNotReported"
   ]
  },
  {
   "id": "778.51-degraded-row-of-a-closed-one",
   "tests": ":spire-orchestrator:test --rerun --tests *.PullRequestCloseReadsTest --tests *.AttentionClosedPullRequestTest --tests *.PullRequestCloseTest",
   "expect": [
    "AttentionClosedPullRequestTest.aDegradedReviewOnAClosedPrIsNotReported"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/attention/ReviewAttentionRows.java",
     "AND lower(status) = 'completed'\n                   AND pr_state = 'OPEN'\n",
     "AND lower(status) = 'completed'\n"
    ]
   ],
   "param": []
  },
  {
   "id": "778.63-reopened-still-counts-as-ended",
   "tests": ":spire-orchestrator:test --rerun --tests *.PullRequestCloseReadsTest --tests *.AttentionClosedPullRequestTest --tests *.PullRequestCloseTest",
   "expect": [
    "PullRequestCloseTest.aCloseAfterAReopeningIsDone",
    "PullRequestCloseReadsTest.theRowSaysWhetherTheCloseIsComplete"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestCloseReads.java",
     "state.equals(prState) && lastClose > lastReport",
     "state.equals(prState)"
    ]
   ],
   "param": []
  },
  {
   "id": "778.64-another-state-counts-as-ended",
   "tests": ":spire-orchestrator:test --rerun --tests *.PullRequestCloseReadsTest --tests *.AttentionClosedPullRequestTest --tests *.PullRequestCloseTest",
   "expect": [
    "PullRequestCloseReadsTest.theRowSaysWhetherTheCloseIsComplete"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestCloseReads.java",
     "state.equals(prState) && lastClose > lastReport",
     "lastClose > lastReport"
    ]
   ],
   "param": []
  }
 ],
 "forge": [
  {
   "id": "778.26-cut-list-is-complete",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubEndedPullRequestTest --tests *.GitHubGraphQlExceptionTest",
   "expect": [
    "GitHubOpenPullRequestsTest.aListLongerThanTheBoundIsCutShortWithNoNumbers"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubOpenPullRequests.java",
     "return OpenPullRequests.cutShort();",
     "return OpenPullRequests.complete(numbers);"
    ]
   ],
   "param": []
  },
  {
   "id": "778.27-only-the-first-page",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubEndedPullRequestTest --tests *.GitHubGraphQlExceptionTest",
   "expect": [
    "GitHubOpenPullRequestsTest.everyPageIsReadUntilAShortOne"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubOpenPullRequests.java",
     "if (pulls.size() < PAGE_SIZE) return",
     "if (true) return"
    ]
   ],
   "param": []
  },
  {
   "id": "778.28-entry-with-no-number",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubEndedPullRequestTest --tests *.GitHubGraphQlExceptionTest",
   "expect": [
    "GitHubOpenPullRequestsTest.anAnswerThatIsNoListOfPullRequestsFailsTheRead"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubOpenPullRequests.java",
     "        if (number < 1) throw unreadable(repo);\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.53-object-is-a-list",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubEndedPullRequestTest --tests *.GitHubGraphQlExceptionTest",
   "expect": [
    "GitHubOpenPullRequestsTest.anEmptyObjectIsNoEmptyList"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubOpenPullRequests.java",
     "            if (!pulls.isArray()) throw unreadable(repo);\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.77-full-last-page-is-cut-short",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubEndedPullRequestTest --tests *.GitHubGraphQlExceptionTest",
   "expect": [
    "GitHubOpenPullRequestsTest.aListOfExactlyTheBoundIsComplete"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubOpenPullRequests.java",
     "            if (page > MAX_PAGES && !pulls.isEmpty()) return OpenPullRequests.cutShort();\n",
     ""
    ],
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubOpenPullRequests.java",
     "            if (pulls.size() < PAGE_SIZE) return OpenPullRequests.complete(numbers);\n",
     "            if (pulls.size() < PAGE_SIZE) return OpenPullRequests.complete(numbers);\n            if (page == MAX_PAGES) return OpenPullRequests.cutShort();\n"
    ]
   ],
   "param": []
  },
  {
   "id": "778.29-no-merged-is-a-close",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubEndedPullRequestTest --tests *.GitHubGraphQlExceptionTest",
   "expect": [
    "GitHubOpenPullRequestsTest.anAnswerWithoutMergedIsNotKnown",
    "GitHubReviewFallbackTest.anAnswerWithoutMergedFailsTheRead"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubOnePullRequest.java",
     "return merged.isBoolean() ? PullRequestPhase.of(pull.path(\"state\").asText(\"\"), merged.asBoolean())\n                : PullRequestPhase.UNKNOWN;",
     "return PullRequestPhase.of(pull.path(\"state\").asText(\"\"), merged.asBoolean());"
    ]
   ],
   "param": []
  },
  {
   "id": "778.78-text-is-a-number",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubEndedPullRequestTest --tests *.GitHubGraphQlExceptionTest",
   "expect": [
    "GitHubOpenPullRequestsTest.aNumberThatIsNoWholePositiveOneFailsTheRead",
    "GitHubOpenPullRequestsTest.anAnswerAboutAnotherPullRequestFailsTheRead"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubOnePullRequest.java",
     "return number.isIntegralNumber() && number.canConvertToLong() ? Math.max(0, number.asLong()) : 0;",
     "return number.asLong();"
    ]
   ],
   "param": [
    "GitHubOpenPullRequestsTest.aNumberThatIsNoWholePositiveOneFailsTheRead",
    "GitHubOpenPullRequestsTest.anAnswerAboutAnotherPullRequestFailsTheRead"
   ]
  },
  {
   "id": "778.79-another-pull-request-answers",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubEndedPullRequestTest --tests *.GitHubGraphQlExceptionTest",
   "expect": [
    "GitHubOpenPullRequestsTest.anAnswerAboutAnotherPullRequestFailsTheRead"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubOnePullRequest.java",
     "phaseIn(numbered(client.getJsonWithin(path(repo, number), limit), repo, number))",
     "phaseIn(client.getJsonWithin(path(repo, number), limit))"
    ]
   ],
   "param": [
    "GitHubOpenPullRequestsTest.anAnswerAboutAnotherPullRequestFailsTheRead"
   ]
  },
  {
   "id": "778.80-fallback-reads-with-no-phase",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubEndedPullRequestTest --tests *.GitHubGraphQlExceptionTest",
   "expect": [
    "GitHubReviewFallbackTest.anAnswerWithoutMergedFailsTheRead"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubPullRequestLander.java",
     "pulls.readWithPhase(",
     "pulls.read("
    ]
   ],
   "param": []
  },
  {
   "id": "778.43-rollup-reads-an-ended-one",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubEndedPullRequestTest --tests *.GitHubGraphQlExceptionTest",
   "expect": [
    "GitHubEndedPullRequestTest.anEndedPullRequestIsReadWithoutItsChecksAndRequirements"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubRollupChecks.java",
     "            if (ended(pull)) return undecided(pull);\n",
     ""
    ]
   ],
   "param": [
    "GitHubEndedPullRequestTest.anEndedPullRequestIsReadWithoutItsChecksAndRequirements"
   ]
  },
  {
   "id": "778.44-rest-reads-an-ended-one",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubEndedPullRequestTest --tests *.GitHubGraphQlExceptionTest",
   "expect": [
    "GitHubReviewFallbackTest.aMergedPullRequestIsReadWithoutItsRequirements"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubPullRequestLander.java",
     "if (GitHubOnePullRequest.phaseIn(found).ended()) {",
     "if (false) {"
    ]
   ],
   "param": []
  },
  {
   "id": "778.45-page-with-no-limit",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubEndedPullRequestTest --tests *.GitHubGraphQlExceptionTest",
   "expect": [
    "GitHubOpenPullRequestsTest.aBodyThatStallsEndsAtTheLimit"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubOpenPullRequests.java",
     "client.getJsonWithin(path, left)",
     "client.getIdentityJson(path)"
    ]
   ],
   "param": []
  },
  {
   "id": "778.46-phase-with-no-limit",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubEndedPullRequestTest --tests *.GitHubGraphQlExceptionTest",
   "expect": [
    "GitHubOpenPullRequestsTest.aBodyThatStallsEndsAtTheLimit"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubOnePullRequest.java",
     "client.getJsonWithin(path(repo, number), limit)",
     "client.getIdentityJson(path(repo, number))"
    ]
   ],
   "param": []
  },
  {
   "id": "778.81-error-hides-the-end",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubEndedPullRequestTest --tests *.GitHubGraphQlExceptionTest",
   "expect": [
    "GitHubEndedPullRequestTest.anErrorOfTheChecksDoesNotHideThatThePullRequestEnded"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubRollupChecks.java",
     "            JsonNode data = fault.dataBeside",
     "            if (true) throw fault;\n            JsonNode data = fault.dataBeside"
    ]
   ],
   "param": []
  },
  {
   "id": "778.82-error-of-an-open-one-is-hidden",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubEndedPullRequestTest --tests *.GitHubGraphQlExceptionTest",
   "expect": [
    "GitHubEndedPullRequestTest.anErrorOfTheChecksDoesNotHideThatThePullRequestEnded"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubRollupChecks.java",
     " || !ended(pull)) throw fault;",
     ") throw fault;"
    ]
   ],
   "param": []
  },
  {
   "id": "778.83-error-in-any-place",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubEndedPullRequestTest --tests *.GitHubGraphQlExceptionTest",
   "expect": [
    "GitHubGraphQlExceptionTest.theDataBesideAFieldIsGivenWhenNoErrorIsElsewhere"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubGraphQlException.java",
     "            if (!isWithin(error.path(\"path\"), field)) return Optional.empty();\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.30-default-list-is-complete",
   "tests": ":spire-contract:test --rerun --tests *.PortDefaultsTest",
   "expect": [
    "PortDefaultsTest.aLanderThatCannotListOpenPullRequestsSaysSo"
   ],
   "edits": [
    [
     "spire-contract/src/main/java/dev/codespire/contract/port/PullRequestLander.java",
     "return OpenPullRequests.unsupported();",
     "return OpenPullRequests.complete(Set.of());"
    ]
   ],
   "param": []
  },
  {
   "id": "778.31-odd-state-is-a-close",
   "tests": ":spire-contract:test --rerun --tests *.PortDefaultsTest",
   "expect": [
    "PortDefaultsTest.onlyAMergeOrTheWordClosedEndsAPullRequest"
   ],
   "edits": [
    [
     "spire-contract/src/main/java/dev/codespire/contract/port/PullRequestLander.java",
     "? OPEN : UNKNOWN;",
     "? OPEN : CLOSED;"
    ]
   ],
   "param": []
  }
 ]
};

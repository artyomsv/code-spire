export const G={
 "close": [
  {
   "id": "777.1-ignores-a-newer-report",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "PullRequestCloseTest.aReportSinceTheReadClosesNothing",
    "ChecksWaitResolverTest.aPullRequestReportedDuringTheReadKeepsWaiting"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     " || row.orElseThrow().lastReport() != seen.lastReport()",
     ""
    ]
   ]
  },
  {
   "id": "777.2-closes-an-archived-review",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "PullRequestCloseTest.anArchivedReviewStaysFrozen"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     " || row.orElseThrow().archived()",
     ""
    ]
   ]
  },
  {
   "id": "777.3-ends-a-newer-round",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "PullRequestCloseTest.aRoundThatStartedSinceKeepsItsRun"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "        if (state.round() != seen.round()) return false;\n",
     ""
    ]
   ]
  },
  {
   "id": "777.4-refused-command-counts-as-ended",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "PullRequestCloseTest.aRoundAcceptedInsideTheCloseKeepsItsRun"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "return !lifecycle.handle(seen.reviewId(),\n                new RecordCommand.SkipReview(state.currentCommit(), state.round(), reason.name())).isEmpty();",
     "lifecycle.handle(seen.reviewId(),\n                new RecordCommand.SkipReview(state.currentCommit(), state.round(), reason.name()));\n        return true;"
    ]
   ]
  },
  {
   "id": "777.5-cancel-in-place-of-skip",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "PullRequestCloseTest.aRoundAcceptedInsideTheCloseKeepsItsRun",
    "ChecksWaitResolverTest.aMergedPullRequestEndsTheReviewAndStartsNoRun"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "new RecordCommand.SkipReview(state.currentCommit(), state.round(), reason.name())",
     "new RecordCommand.CancelReview(reason.name())"
    ]
   ]
  },
  {
   "id": "777.6-command-for-a-review-with-no-run",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "PullRequestCloseTest.aReviewWithNoRunIsClosedWithNoCommand"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "        if (!state.isReviewing()) return true;\n",
     ""
    ]
   ]
  },
  {
   "id": "777.7-no-round-lock",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "PullRequestCloseTest.theCloseHoldsTheReviewsRoundLock"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "return rounds.holding(seen.reviewId(), () -> endHolding(seen, reason, how));",
     "return endHolding(seen, reason, how);"
    ]
   ]
  },
  {
   "id": "777.8-unknown-is-a-close",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "PullRequestCloseTest.onlyAMergeOrACloseIsAnEnd",
    "ClosedPullRequestCheckTest.aMissingOneThatIsNotEndedStays",
    "ChecksWaitResolverTest.anUnknownStateOfThePullRequestEndsNothing"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "case CLOSED -> Optional",
     "case CLOSED, UNKNOWN -> Optional"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "case OPEN, UNKNOWN ->",
     "case OPEN ->"
    ]
   ]
  },
  {
   "id": "777.19-wait-ignores-the-end",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "ChecksWaitResolverTest.aMergedPullRequestEndsTheReviewAndStartsNoRun"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitResolver.java",
     "        if (ended.isPresent()) {\n            if (closes.found(seen, ended.orElseThrow(), FOUND)) drop(wait);\n            return;\n        }\n",
     ""
    ]
   ]
  },
  {
   "id": "777.20-unreadable-read-ends-the-review",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "ChecksWaitResolverTest.anUnreadableReadNeverEndsTheReview"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitResolver.java",
     "return verdict.kind() == ChecksVerdict.Kind.UNREADABLE ? Optional.empty()\n                : PullRequestClose.reasonOf(verdict.phase());",
     "return PullRequestClose.reasonOf(verdict.phase());"
    ]
   ]
  },
  {
   "id": "777.21-drops-the-wait-always",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "ChecksWaitResolverTest.aPullRequestReportedDuringTheReadKeepsWaiting"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitResolver.java",
     "if (closes.found(seen, ended.orElseThrow(), FOUND)) drop(wait);",
     "closes.found(seen, ended.orElseThrow(), FOUND);\n            drop(wait);"
    ]
   ]
  },
  {
   "id": "777.22-wait-looks-after-the-read",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "ChecksWaitResolverTest.aPullRequestReportedDuringTheReadKeepsWaiting"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitResolver.java",
     "        PullRequestClose.Seen seen = closes.seen(wait.reviewId(), wait.round());\n",
     ""
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitResolver.java",
     "        ChecksVerdict verdict = reader.read(wait);\n",
     "        ChecksVerdict verdict = reader.read(wait);\n        PullRequestClose.Seen seen = closes.seen(wait.reviewId(), wait.round());\n"
    ]
   ]
  },
  {
   "id": "777.23-verdict-without-the-phase",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "ChecksWaitDecisionTest.aClosedOrMergedPullRequestsVerdictSaysSo"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksVerdict.java",
     "return verdict.in(PullRequestPhase.of(pullRequest.state(), pullRequest.merged()));",
     "return verdict;"
    ]
   ]
  },
  {
   "id": "777.32a-answering-mark-stays",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "PullRequestCloseTest.theWebhooksCloseWritesTheStateBeforeItStopsTheRuns"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "        projection.setAnswering(reviewId, false);\n",
     ""
    ]
   ]
  },
  {
   "id": "777.32b-no-history-line",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "PullRequestCloseTest.theWebhooksCloseWritesTheStateBeforeItStopsTheRuns"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "        projection.appendEvent(reviewId, \"integration\", \"PullRequestClosed\", wordsOf(reason));\n",
     ""
    ]
   ]
  },
  {
   "id": "777.33-webhook-stops-the-runs-first",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "PullRequestCloseTest.theWebhooksCloseWritesTheStateBeforeItStopsTheRuns"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "        projection.setPrState(reviewId, stateOf(reason));\n",
     "        reviewRuns.close(reviewId);\n        projection.setPrState(reviewId, stateOf(reason));\n"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "the run's end above is the lifecycle's.\n        reviewRuns.close(reviewId);\n",
     "the run's end above is the lifecycle's.\n"
    ]
   ]
  },
  {
   "id": "777.34-found-close-stops-the-runs-first",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "PullRequestCloseTest.aMergedPullRequestEndsItsReview"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "        PullRequestEnd.Outcome outcome = projection.endPullRequest(",
     "        reviewRuns.close(reviewId);\n        PullRequestEnd.Outcome outcome = projection.endPullRequest("
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "        reviewRuns.close(reviewId);\n        return true;\n",
     "        return true;\n"
    ]
   ]
  },
  {
   "id": "777.35-ignores-moved-on",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "PullRequestCloseTest.aReportDuringTheCloseStopsNoRun"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestClose.java",
     "        if (outcome == PullRequestEnd.Outcome.MOVED_ON) return false;\n",
     ""
    ]
   ]
  }
 ],
 "check": [
  {
   "id": "777.9-cut-list-counts-as-complete",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "ClosedPullRequestCheckTest.aListCutShortReadsAndClosesNothing"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "return switch (open.answer()) {",
     "return switch (open.answer() == OpenPullRequests.Answer.CUT_SHORT ? OpenPullRequests.Answer.COMPLETE : open.answer()) {"
    ]
   ]
  },
  {
   "id": "777.10-unsupported-counts-as-complete",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "ClosedPullRequestCheckTest.aForgeThatCannotListIsLeftAlone"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "return switch (open.answer()) {",
     "return switch (open.answer() == OpenPullRequests.Answer.UNSUPPORTED ? OpenPullRequests.Answer.COMPLETE : open.answer()) {"
    ]
   ]
  },
  {
   "id": "777.11-failed-list-stops-the-check",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "ClosedPullRequestCheckTest.aFailedListClosesNothingAndStopsNoOtherRepository"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "            if (!limitReached(asked, failure, limited)) {",
     "            if (true) throw failure;\n            if (!limitReached(asked, failure, limited)) {"
    ]
   ]
  },
  {
   "id": "777.12-failed-read-stops-the-check",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "ClosedPullRequestCheckTest.aFailedReadClosesNothingAndStopsNoOtherReview"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "            if (!limitReached(missing.account(), failure, limited)) {",
     "            if (true) throw failure;\n            if (!limitReached(missing.account(), failure, limited)) {"
    ]
   ]
  },
  {
   "id": "777.13-missing-means-merged",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "ClosedPullRequestCheckTest.aMissingOneThatIsNotEndedStays"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "            Optional<CloseReason> ended = PullRequestClose.reasonOf(\n                    missing.reader().phaseOf(review.repo(), review.prId()));\n",
     "            Optional<CloseReason> ended = Optional.of(CloseReason.MERGED);\n"
    ]
   ]
  },
  {
   "id": "777.14-check-looks-after-the-read",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "ClosedPullRequestCheckTest.aReviewMissingFromTheListIsReadAloneAndClosed"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "            PullRequestClose.Seen seen = closes.seen(review.reviewId());\n            Optional<CloseReason> ended = PullRequestClose.reasonOf(\n                    missing.reader().phaseOf(review.repo(), review.prId()));\n",
     "            Optional<CloseReason> ended = PullRequestClose.reasonOf(\n                    missing.reader().phaseOf(review.repo(), review.prId()));\n            PullRequestClose.Seen seen = closes.seen(review.reviewId());\n"
    ]
   ]
  },
  {
   "id": "777.15-cursor-does-not-move",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "ClosedPullRequestCheckTest.oneCheckReadsABoundedNumberAndTheNextGoesOnAfterThem"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "            if (!kept) cursor.set(one.reviewId());\n",
     ""
    ]
   ]
  },
  {
   "id": "777.16-no-bound",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "ClosedPullRequestCheckTest.oneCheckReadsABoundedNumberAndTheNextGoesOnAfterThem"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "            if (read == READS) break;\n",
     ""
    ]
   ]
  },
  {
   "id": "777.47-cursor-passes-a-limited-review",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "ClosedPullRequestCheckTest.theNextCheckBeginsWithTheReviewThatALimitKeptBack"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "            if (!kept) cursor.set(one.reviewId());\n",
     "            cursor.set(one.reviewId());\n"
    ]
   ]
  },
  {
   "id": "777.48-failed-read-holds-the-cursor",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "ClosedPullRequestCheckTest.theNextCheckPassesOverAReviewThatFailed"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "                readAlone(one, limited);\n",
     "                kept |= !readAlone(one, limited);\n"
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
   ]
  },
  {
   "id": "777.49-reads-with-a-limited-account",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "ClosedPullRequestCheckTest.theNextCheckBeginsWithTheReviewThatALimitKeptBack"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     "if (!limited.contains(one.account())) {",
     "if (true) {"
    ]
   ]
  },
  {
   "id": "777.50-lists-with-a-limited-account",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "ClosedPullRequestCheckTest.aLimitedAccountIsAskedForNoMoreLists"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ClosedPullRequestCheck.java",
     " || limited.contains(account.orElseThrow().id())",
     ""
    ]
   ]
  },
  {
   "id": "777.25a-list-is-not-forwarded",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "ProviderClientsUsageTest.theCloseChecksReadsReachTheForgeAndAreCounted"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/provider/ReadOnlyLander.java",
     "    @Override\n    public OpenPullRequests openPullRequests(RepoRef repo) {\n        return lander.openPullRequests(repo);\n    }\n",
     ""
    ]
   ]
  },
  {
   "id": "777.25b-phase-is-not-forwarded",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "ProviderClientsUsageTest.theCloseChecksReadsReachTheForgeAndAreCounted"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/provider/ReadOnlyLander.java",
     "    @Override\n    public PullRequestPhase phaseOf(RepoRef repo, long pullRequest) {\n        return lander.phaseOf(repo, pullRequest);\n    }\n",
     ""
    ]
   ]
  },
  {
   "id": "777.42-rerun-does-not-ask-again",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "ReviewRerunRoundLockTest.aPullRequestThatEndedWhileTheRerunWaitedStartsNoRound"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/ReviewRerunService.java",
     "        String reviewId = request.reviewId();\n        refuseUnlessOpen(reviewId);\n",
     "        String reviewId = request.reviewId();\n"
    ]
   ]
  },
  {
   "id": "777.52-open-before-the-line",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.PullRequestCloseTest --tests *.ClosedPullRequestCheckTest --tests *.ChecksWaitResolverTest --tests *.ChecksWaitDecisionTest --tests *.ProviderClientsUsageTest --tests *.ReviewRerunRoundLockTest --tests *.IntegrationSagaReportOrderTest",
   "expect": [
    "IntegrationSagaReportOrderTest.theHistoryLineIsWrittenBeforeTheStateOpen"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/IntegrationSaga.java",
     "        projection.appendEvent(reviewId, \"integration\", \"PullRequestEventReceived\",\n                e.action().name().toLowerCase(Locale.ROOT) + \" · head \" + commit);\n        // After the line above: PullRequestEnd.write relies on this order.\n        projection.setPrState(reviewId, \"OPEN\");\n",
     "        projection.setPrState(reviewId, \"OPEN\");\n        projection.appendEvent(reviewId, \"integration\", \"PullRequestEventReceived\",\n                e.action().name().toLowerCase(Locale.ROOT) + \" · head \" + commit);\n        // After the line above: PullRequestEnd.write relies on this order.\n"
    ]
   ]
  }
 ],
 "db": [
  {
   "id": "777.17a-lists-ended-ones",
   "tests": ":spire-orchestrator:test --rerun --tests *.PullRequestEndIT --tests *.PullRequestCloseReadsTest --tests *.AttentionQueriesTest",
   "expect": [
    "PullRequestCloseReadsTest.anEndedOneAndAnArchivedOneAreNot"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestCloseReads.java",
     "WHERE pr_state = 'OPEN' AND archived_at",
     "WHERE archived_at"
    ]
   ]
  },
  {
   "id": "777.17b-lists-archived-ones",
   "tests": ":spire-orchestrator:test --rerun --tests *.PullRequestEndIT --tests *.PullRequestCloseReadsTest --tests *.AttentionQueriesTest",
   "expect": [
    "PullRequestCloseReadsTest.anEndedOneAndAnArchivedOneAreNot"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestCloseReads.java",
     " AND archived_at IS NULL",
     ""
    ]
   ]
  },
  {
   "id": "777.18-every-line-is-a-report",
   "tests": ":spire-orchestrator:test --rerun --tests *.PullRequestEndIT --tests *.PullRequestCloseReadsTest --tests *.AttentionQueriesTest",
   "expect": [
    "PullRequestCloseReadsTest.theRowSaysWhereTheLastReportIs"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestCloseReads.java",
     " AND e.type = ?",
     ""
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/pipeline/PullRequestCloseReads.java",
     "            statement.setString(1, PullRequestEnd.REPORT);\n            statement.setString(2, reviewId);\n",
     "            statement.setString(1, reviewId);\n"
    ]
   ]
  },
  {
   "id": "777.24-failed-row-of-a-closed-one",
   "tests": ":spire-orchestrator:test --rerun --tests *.PullRequestEndIT --tests *.PullRequestCloseReadsTest --tests *.AttentionQueriesTest",
   "expect": [
    "AttentionQueriesTest.aFailedReviewOnAClosedPrIsNotReported"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/attention/ReviewAttentionRows.java",
     "WHERE lower(status) = 'failed'\n                   AND pr_state = 'OPEN'\n",
     "WHERE lower(status) = 'failed'\n"
    ]
   ]
  },
  {
   "id": "777.51-degraded-row-of-a-closed-one",
   "tests": ":spire-orchestrator:test --rerun --tests *.PullRequestEndIT --tests *.PullRequestCloseReadsTest --tests *.AttentionQueriesTest",
   "expect": [
    "AttentionQueriesTest.aDegradedReviewOnAClosedPrIsNotReported"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/attention/ReviewAttentionRows.java",
     "AND lower(status) = 'completed'\n                   AND pr_state = 'OPEN'\n",
     "AND lower(status) = 'completed'\n"
    ]
   ]
  },
  {
   "id": "777.36a-no-transaction",
   "tests": ":spire-orchestrator:test --rerun --tests *.PullRequestEndIT --tests *.PullRequestCloseReadsTest --tests *.AttentionQueriesTest",
   "expect": [
    "PullRequestEndIT.aFaultLeavesTheReviewOpen"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/readmodel/ReviewProjection.java",
     "            c.setAutoCommit(false);\n            try {\n                outcome = end.write(c);",
     "            try {\n                outcome = end.write(c);"
    ]
   ]
  },
  {
   "id": "777.36b-commits-after-a-fault",
   "tests": ":spire-orchestrator:test --rerun --tests *.PullRequestEndIT --tests *.PullRequestCloseReadsTest --tests *.AttentionQueriesTest",
   "expect": [
    "PullRequestEndIT.aFaultLeavesTheReviewOpen"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/readmodel/ReviewProjection.java",
     "                c.rollback();\n                throw e;\n            } finally {\n                c.setAutoCommit(true);\n            }\n        } catch (SQLException e) {\n            throw new IllegalStateException(\"The end of the pull request of",
     "                c.commit();\n                throw e;\n            } finally {\n                c.setAutoCommit(true);\n            }\n        } catch (SQLException e) {\n            throw new IllegalStateException(\"The end of the pull request of"
    ]
   ]
  },
  {
   "id": "777.37-write-ignores-a-newer-report",
   "tests": ":spire-orchestrator:test --rerun --tests *.PullRequestEndIT --tests *.PullRequestCloseReadsTest --tests *.AttentionQueriesTest",
   "expect": [
    "PullRequestEndIT.aNewerReportWins",
    "PullRequestEndIT.aReopeningThatHoldsTheRowWins"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/readmodel/PullRequestEnd.java",
     "        if (lastReportNow(c) != lastReport) return Outcome.MOVED_ON;\n",
     ""
    ]
   ]
  },
  {
   "id": "777.38-looks-before-the-lock",
   "tests": ":spire-orchestrator:test --rerun --tests *.PullRequestEndIT --tests *.PullRequestCloseReadsTest --tests *.AttentionQueriesTest",
   "expect": [
    "PullRequestEndIT.aReopeningThatHoldsTheRowWins"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/readmodel/PullRequestEnd.java",
     "        try (PreparedStatement lock = c.prepareStatement(LOCK)) {\n",
     "        long reported = lastReportNow(c);\n        try (PreparedStatement lock = c.prepareStatement(LOCK)) {\n"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/readmodel/PullRequestEnd.java",
     "        if (lastReportNow(c) != lastReport) return Outcome.MOVED_ON;\n",
     "        if (reported != lastReport) return Outcome.MOVED_ON;\n"
    ]
   ]
  },
  {
   "id": "777.39-ended-twice",
   "tests": ":spire-orchestrator:test --rerun --tests *.PullRequestEndIT --tests *.PullRequestCloseReadsTest --tests *.AttentionQueriesTest",
   "expect": [
    "PullRequestEndIT.anEndedReviewGetsNoSecondLine"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/readmodel/PullRequestEnd.java",
     "                if (!OPEN.equals(row.getString(\"pr_state\"))) return Outcome.ENDED_BEFORE;\n",
     ""
    ]
   ]
  },
  {
   "id": "777.40-writes-an-archived-one",
   "tests": ":spire-orchestrator:test --rerun --tests *.PullRequestEndIT --tests *.PullRequestCloseReadsTest --tests *.AttentionQueriesTest",
   "expect": [
    "PullRequestEndIT.anArchivedReviewAndAMissingOneAreLeftAlone"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/readmodel/PullRequestEnd.java",
     " || row.getBoolean(\"archived\")",
     ""
    ]
   ]
  },
  {
   "id": "777.41-answering-stays",
   "tests": ":spire-orchestrator:test --rerun --tests *.PullRequestEndIT --tests *.PullRequestCloseReadsTest --tests *.AttentionQueriesTest",
   "expect": [
    "PullRequestEndIT.theStateTheMarkAndTheLineAreWritten"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/readmodel/PullRequestEnd.java",
     "answering = false, ",
     ""
    ]
   ]
  }
 ],
 "forge": [
  {
   "id": "777.26-cut-list-is-complete",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubRollupChecksFaultsTest",
   "expect": [
    "GitHubOpenPullRequestsTest.aListLongerThanTheBoundIsCutShortWithNoNumbers"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubOpenPullRequests.java",
     "return OpenPullRequests.cutShort();",
     "return OpenPullRequests.complete(numbers);"
    ]
   ]
  },
  {
   "id": "777.27-only-the-first-page",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubRollupChecksFaultsTest",
   "expect": [
    "GitHubOpenPullRequestsTest.everyPageIsReadUntilAShortOne"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubOpenPullRequests.java",
     "if (pulls.size() < PAGE_SIZE) return",
     "if (true) return"
    ]
   ]
  },
  {
   "id": "777.28-entry-with-no-number",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubRollupChecksFaultsTest",
   "expect": [
    "GitHubOpenPullRequestsTest.anAnswerThatIsNoListOfPullRequestsFailsTheRead"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubOpenPullRequests.java",
     "        if (number < 1) throw unreadable(repo);\n",
     ""
    ]
   ]
  },
  {
   "id": "777.53-object-is-a-list",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubRollupChecksFaultsTest",
   "expect": [
    "GitHubOpenPullRequestsTest.anEmptyObjectIsNoEmptyList"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubOpenPullRequests.java",
     "            if (!pulls.isArray()) throw unreadable(repo);\n",
     ""
    ]
   ]
  },
  {
   "id": "777.29-no-merged-is-a-close",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubRollupChecksFaultsTest",
   "expect": [
    "GitHubOpenPullRequestsTest.anAnswerWithoutMergedIsNotKnown"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubPullRequestLander.java",
     "return merged.isBoolean() ? PullRequestPhase.of(pull.path(\"state\").asText(\"\"), merged.asBoolean())\n                : PullRequestPhase.UNKNOWN;",
     "return PullRequestPhase.of(pull.path(\"state\").asText(\"\"), merged.asBoolean());"
    ]
   ]
  },
  {
   "id": "777.43-rollup-reads-an-ended-one",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubRollupChecksFaultsTest",
   "expect": [
    "GitHubRollupChecksFaultsTest.anEndedPullRequestIsReadWithoutItsChecksAndRequirements"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubRollupChecks.java",
     "            if (ended(pull)) return undecided(pull);\n",
     ""
    ]
   ]
  },
  {
   "id": "777.44-rest-reads-an-ended-one",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubRollupChecksFaultsTest",
   "expect": [
    "GitHubReviewFallbackTest.aMergedPullRequestIsReadWithoutItsRequirements"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubPullRequestLander.java",
     "        if (phaseIn(found).ended()) {",
     "        if (false) {"
    ]
   ]
  },
  {
   "id": "777.45-page-with-no-limit",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubRollupChecksFaultsTest",
   "expect": [
    "GitHubOpenPullRequestsTest.aBodyThatStallsEndsAtTheLimit"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubOpenPullRequests.java",
     "client.getJsonWithin(path, left)",
     "client.getIdentityJson(path)"
    ]
   ]
  },
  {
   "id": "777.46-phase-with-no-limit",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest --tests *.GitHubReviewFallbackTest --tests *.GitHubRollupChecksFaultsTest",
   "expect": [
    "GitHubOpenPullRequestsTest.aBodyThatStallsEndsAtTheLimit"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubPullRequestLander.java",
     "client.getJsonWithin(repoPath(repo) + \"/pulls/\" + pullRequest, limit)",
     "client.getIdentityJson(repoPath(repo) + \"/pulls/\" + pullRequest)"
    ]
   ]
  },
  {
   "id": "777.30-default-list-is-complete",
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
   ]
  },
  {
   "id": "777.31-odd-state-is-a-close",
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
   ]
  }
 ]
};

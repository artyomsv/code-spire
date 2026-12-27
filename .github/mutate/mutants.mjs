export const G={
 "wait": [
  {
   "id": "778.19-wait-ignores-the-end",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ChecksWaitResolverTest --tests *.ReviewLifecyclePublishAgainTest",
   "expect": [
    "ChecksWaitClosedTest.aMergedPullRequestSendsItsCloseAndStartsNoRun"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitResolver.java",
     "        if (end.isPresent()) {\n            ends.ended(wait.run(), askedAt);\n            closes.send(asked, end.orElseThrow(), FOUND);\n            return;\n        }\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.20-unreadable-read-is-an-end",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ChecksWaitResolverTest --tests *.ReviewLifecyclePublishAgainTest",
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
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ChecksWaitResolverTest --tests *.ReviewLifecyclePublishAgainTest",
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
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ChecksWaitResolverTest --tests *.ReviewLifecyclePublishAgainTest",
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
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ChecksWaitResolverTest --tests *.ReviewLifecyclePublishAgainTest",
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
   "id": "778.91-end-is-not-marked",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ChecksWaitResolverTest --tests *.ReviewLifecyclePublishAgainTest",
   "expect": [
    "ChecksWaitClosedTest.theTimeoutStartsNoWaitWhosePullRequestEnded",
    "ChecksWaitClosedTest.theDropOfAnEarlierRoundKeepsTheMark"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitResolver.java",
     "            ends.ended(wait.run(), askedAt);\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.92-clock-after-the-read",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ChecksWaitResolverTest --tests *.ReviewLifecyclePublishAgainTest",
   "expect": [
    "ChecksWaitClosedTest.anOlderOpenAnswerStartsNothing"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitResolver.java",
     "        Instant askedAt = ends.now();\n",
     ""
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitResolver.java",
     "        ChecksVerdict verdict = reader.read(wait);\n        Optional<CloseReason> end",
     "        ChecksVerdict verdict = reader.read(wait);\n        Instant askedAt = ends.now();\n        Optional<CloseReason> end"
    ]
   ],
   "param": []
  },
  {
   "id": "778.93-unreadable-read-removes-the-mark",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ChecksWaitResolverTest --tests *.ReviewLifecyclePublishAgainTest",
   "expect": [
    "ChecksWaitClosedTest.theTimeoutStartsNoWaitWhosePullRequestEnded"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitResolver.java",
     "if (readable && verdict.pullRequestOpen())",
     "if (verdict.pullRequestOpen())"
    ]
   ],
   "param": []
  },
  {
   "id": "778.94-any-readable-read-removes-the-mark",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ChecksWaitResolverTest --tests *.ReviewLifecyclePublishAgainTest",
   "expect": [
    "ChecksWaitClosedTest.theTimeoutStartsNoWaitWhosePullRequestEnded"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitResolver.java",
     "if (readable && verdict.pullRequestOpen())",
     "if (readable)"
    ]
   ],
   "param": []
  },
  {
   "id": "778.95-mark-stays",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ChecksWaitResolverTest --tests *.ReviewLifecyclePublishAgainTest",
   "expect": [
    "ChecksWaitClosedTest.aReopenedPullRequestStartsOnTheTimeout"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitResolver.java",
     "        if (readable && verdict.pullRequestOpen()) ends.open(wait.run(), askedAt);\n",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.96-only-the-last-event",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ChecksWaitResolverTest --tests *.ReviewLifecyclePublishAgainTest",
   "expect": [
    "ReviewLifecyclePublishAgainTest.aCancelBeforeAReplyIsPublishedAgain"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/lifecycle/ReviewLifecycleService.java",
     "                if (reason.equals(cancelled.reason())) publish(envelope);\n                return;\n            }\n",
     "                if (reason.equals(cancelled.reason())) publish(envelope);\n                return;\n            }\n            return;\n"
    ]
   ],
   "param": []
  },
  {
   "id": "778.97-cancel-of-an-older-round",
   "tests": ":spire-orchestrator:test --rerun -x quarkusBuild --tests *.ChecksWaitClosedTest --tests *.ChecksWaitDecisionTest --tests *.ChecksWaitResolverTest --tests *.ReviewLifecyclePublishAgainTest",
   "expect": [
    "ReviewLifecyclePublishAgainTest.nothingElseIsPublishedAgain"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/lifecycle/ReviewLifecycleService.java",
     "            if (envelope.payload() instanceof DomainEvent.ReviewRequested) return;\n",
     ""
    ]
   ],
   "param": []
  }
 ],
 "db": [
  {
   "id": "778.84-claims-a-marked-round",
   "tests": ":spire-orchestrator:test --rerun --tests *.ChecksWaitEndsTest --tests *.ChecksWaitStoreTest",
   "expect": [
    "ChecksWaitEndsTest.theMarkRefusesEveryClaim"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitStore.java",
     " AND ended_read_at IS NULL",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.85-new-round-keeps-the-mark",
   "tests": ":spire-orchestrator:test --rerun --tests *.ChecksWaitEndsTest --tests *.ChecksWaitStoreTest",
   "expect": [
    "ChecksWaitEndsTest.aNewRoundStartsWithoutTheMark"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitStore.java",
     "ended_read_at = NULL, ",
     ""
    ]
   ],
   "param": []
  },
  {
   "id": "778.86-older-read-moves-the-mark-back",
   "tests": ":spire-orchestrator:test --rerun --tests *.ChecksWaitEndsTest --tests *.ChecksWaitStoreTest",
   "expect": [
    "ChecksWaitEndsTest.anOlderReadDoesNotMoveTheMarkBack"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitEnds.java",
     "GREATEST(ended_read_at, ?)",
     "?"
    ]
   ],
   "param": []
  },
  {
   "id": "778.87-any-open-read-removes-the-mark",
   "tests": ":spire-orchestrator:test --rerun --tests *.ChecksWaitEndsTest --tests *.ChecksWaitStoreTest",
   "expect": [
    "ChecksWaitEndsTest.onlyAnOpenReadThatBeganLaterRemovesTheMark"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitEnds.java",
     "RUN + \" AND ended_read_at < ?\"",
     "RUN"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitEnds.java",
     "            statement.setInt(2, run.round());\n            statement.setTimestamp(3, Timestamp.from(began));\n",
     "            statement.setInt(2, run.round());\n"
    ]
   ],
   "param": []
  },
  {
   "id": "778.88-same-moment-removes-the-mark",
   "tests": ":spire-orchestrator:test --rerun --tests *.ChecksWaitEndsTest --tests *.ChecksWaitStoreTest",
   "expect": [
    "ChecksWaitEndsTest.onlyAnOpenReadThatBeganLaterRemovesTheMark"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitEnds.java",
     "ended_read_at < ?",
     "ended_read_at <= ?"
    ]
   ],
   "param": []
  },
  {
   "id": "778.89-any-round",
   "tests": ":spire-orchestrator:test --rerun --tests *.ChecksWaitEndsTest --tests *.ChecksWaitStoreTest",
   "expect": [
    "ChecksWaitEndsTest.aNewRoundStartsWithoutTheMark",
    "ChecksWaitEndsTest.anEarlierRoundDoesNotRemoveTheMark"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitEnds.java",
     "review_id = ? AND round = ? AND",
     "review_id = ? AND"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitEnds.java",
     "            statement.setInt(3, run.round());\n",
     ""
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitEnds.java",
     "            statement.setInt(2, run.round());\n            statement.setTimestamp(3, Timestamp.from(began));\n",
     "            statement.setTimestamp(2, Timestamp.from(began));\n"
    ]
   ],
   "param": []
  },
  {
   "id": "778.90-time-of-the-transaction",
   "tests": ":spire-orchestrator:test --rerun --tests *.ChecksWaitEndsTest --tests *.ChecksWaitStoreTest",
   "expect": [
    "ChecksWaitEndsTest.theClockGoesOnInsideATransaction"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/review/checks/ChecksWaitEnds.java",
     "SELECT clock_timestamp()",
     "SELECT now()"
    ]
   ],
   "param": []
  }
 ],
 "forge": [
  {
   "id": "778.98-text-of-the-answer-in-the-error",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubOpenPullRequestsTest",
   "expect": [
    "GitHubOpenPullRequestsTest.theTextOfAnAnswerIsNotInTheError"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubOnePullRequest.java",
     "(answered == 0 ? \"no valid number\"\n                    : \"pull request \" + answered)",
     "\"pull request \" + pull.path(\"number\").asText()"
    ]
   ],
   "param": []
  }
 ]
};

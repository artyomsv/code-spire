export const G={
 "one": [
  {
   "id": "r1.1-claim-has-the-whole-life-after-a-fault",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitTooLateTest.aSecondTryThatIsSlowItselfClaimsNothing"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "return hasFailed ? lateFrom : request.permit().expiresAt();",
     "return request.permit().expiresAt();"
    ]
   ]
  },
  {
   "id": "r1.2-first-try-has-half-of-the-life",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitTooLateTest.aFirstTryThatWorksPublishesHoweverLateItIs"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "return hasFailed ? lateFrom : request.permit().expiresAt();",
     "return lateFrom;"
    ]
   ]
  },
  {
   "id": "r1.3-permits-use-the-shared-pool",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitsOnTheControlChannelTest.aCancelIsDoneWhileMorePermitsWaitThanThePoolHasThreads"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/RunControlListener.java",
     "Executor permits = task -> Thread.ofVirtual().name(\"permit\").start(task);",
     "Executor permits = Runnable::run;"
    ]
   ]
  },
  {
   "id": "r1.4-record-is-acked-at-once",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitThreadTest.theRecordIsAckedAtTheEndOfThePermit",
    "PermitThreadTest.aPermitThatFailsIsAckedToo"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/RunControlListener.java",
     "return RunExecution.DONE;",
     "return message.ack();"
    ]
   ]
  },
  {
   "id": "r1.5-record-is-never-acked",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitThreadTest.theRecordIsAckedAtTheEndOfThePermit",
    "PermitThreadTest.aPermitThatFailsIsAckedToo",
    "PermitsOnTheControlChannelTest"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/RunControlListener.java",
     "            RunExecution.ack(message);\n",
     ""
    ]
   ]
  },
  {
   "id": "r1.6-stop-does-not-wait-from-the-arrival",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitThreadTest.aPermitIsInHandBeforeItsThreadBegins"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitHandBack.java",
     "        begins(held); // Before the look at the stop, so one that comes later waits for this permit.\n",
     ""
    ]
   ]
  },
  {
   "id": "r1.7-nor-for-a-drained-worker",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitThreadTest.aStopWaitsForAPermitOfADrainedWorkerBeforeItsThreadBegins"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitHandBack.java",
     "            begins(tries);\n            return () -> handBack(tries);",
     "            return () -> handBack(tries);"
    ]
   ]
  },
  {
   "id": "r1.8-hand-back-after-the-time-of-the-stop",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitTriesTest.aStopWhoseTimeIsOverMakesNoSecondTry"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitHandBack.java",
     "!tries.isStopTimeLeft() || ",
     ""
    ]
   ]
  },
  {
   "id": "r1.9-second-try-after-the-time-of-the-stop",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitTriesTest.aStopWhoseTimeEndsInTheHandBackMakesNoSecondTry"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     " && isStopTimeLeft()",
     ""
    ]
   ]
  },
  {
   "id": "r1.10-hand-back-after-the-tries",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitTriesTest.aLivingWorkerTriesUntilThePermitEnds"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "return !isOver && (",
     "return ("
    ]
   ]
  },
  {
   "id": "r1.11-sibling-wait-ignores-the-stop",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitSiblingTimeTest.theWaitIsAtMostHalfOfWhatIsLeftOfTheStop"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "shorter(half, halfOfTheStop)",
     "half"
    ]
   ]
  },
  {
   "id": "r1.12-decline-without-a-look-at-the-stop",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitSiblingTimeTest.nothingIsDeclinedWhenTheStopIsOverAfterTheWait"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitHandBack.java",
     "return tries.isStopTimeLeft() && worker.declined.decline(",
     "return worker.declined.decline("
    ]
   ]
  },
  {
   "id": "r1.13-failed-look-is-no-fault",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitDuringTheStopTest.aLookForTheUnitThatFailsInTheStopStillGivesThePermitBack"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunWorker.java",
     "before a publisher was asked for\",id);\n            tries.failed();\n",
     "before a publisher was asked for\",id);\n"
    ]
   ]
  },
  {
   "id": "r1.14-failed-claim-is-no-fault",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitDuringTheStopTest.aClaimThatFailedInTheStopLeavesNoPermitWithoutAnAnswer"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunWorker.java",
     "            tries.failed();\n            handBacks.givesUp(",
     "            handBacks.givesUp("
    ]
   ]
  },
  {
   "id": "r1.15-sent-answer-is-asked-for-again",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitThreadTest.anAnswerThatWasSentIsNotAskedForAgain"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "if (!isAnswerKept) {",
     "if (true) {"
    ]
   ]
  },
  {
   "id": "r1.16-answer-that-was-not-sent-is-lost",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitDuringTheStopTest.aGiveBackThatFailsLeavesTheClaimToALivingWorker",
    "PermitTriesTest.nothingIsTriedAgainOnceAPublisherWasAskedFor"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "if (!isAnswerKept) {",
     "if (false) {"
    ]
   ]
  }
 ],
 "two": [
  {
   "id": "old.1-living-worker-tries-once",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitTriesTest.aLivingWorkerPublishesAfterAListThatFailed",
    "PermitTriesTest.aClaimThatFailedIsMadeAgain",
    "PermitTriesTest.aStopBetweenTwoTriesGivesThePermitBack"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunWorker.java",
     "()->!held.isAsked()",
     "()->false"
    ]
   ]
  },
  {
   "id": "old.2-again-after-a-publisher-was-asked-for",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitTriesTest.nothingIsTriedAgainOnceAPublisherWasAskedFor"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunWorker.java",
     "()->!held.isAsked()",
     "()->true"
    ]
   ]
  },
  {
   "id": "old.3-give-back-is-tried-once",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitTriesTest.aDrainedWorkerGivesThePermitBackAfterAListThatFailed",
    "PermitTriesTest.aStoppingWorkerGivesThePermitBackAfterAListThatFailed",
    "PermitTriesTest.aDeclineThatFailedIsMadeAgainWithNoSecondWaitForTheSibling",
    "PermitTriesTest.aDrainedWorkerTriesUntilThePermitEnds"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitHandBack.java",
     "isDeclined(tries), () -> true)",
     "isDeclined(tries), () -> false)"
    ]
   ]
  },
  {
   "id": "old.4-control-must-survive-time-limit-alone",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [],
   "edits": [
    [
     "spire-run-worker/src/test/java/dev/codespire/runworker/PermitTriesTest.java",
     "@QuarkusTest\nclass PermitTriesTest",
     "@QuarkusTest\n@org.junit.jupiter.api.Timeout(30)\nclass PermitTriesTest"
    ],
    [
     "spire-run-worker/src/test/java/dev/codespire/runworker/PermitTooLateTest.java",
     "@QuarkusTest\nclass PermitTooLateTest",
     "@QuarkusTest\n@org.junit.jupiter.api.Timeout(30)\nclass PermitTooLateTest"
    ]
   ]
  },
  {
   "id": "old.4-tries-do-not-end-with-the-permit",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitTriesTest.aLivingWorkerTriesUntilThePermitEnds",
    "PermitTriesTest.aDrainedWorkerTriesUntilThePermitEnds"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "endsAt = expires.isBefore(limit) ? expires : limit;",
     "endsAt = limit;"
    ],
    [
     "spire-run-worker/src/test/java/dev/codespire/runworker/PermitTriesTest.java",
     "@QuarkusTest\nclass PermitTriesTest",
     "@QuarkusTest\n@org.junit.jupiter.api.Timeout(30)\nclass PermitTriesTest"
    ],
    [
     "spire-run-worker/src/test/java/dev/codespire/runworker/PermitTooLateTest.java",
     "@QuarkusTest\nclass PermitTooLateTest",
     "@QuarkusTest\n@org.junit.jupiter.api.Timeout(30)\nclass PermitTooLateTest"
    ]
   ]
  },
  {
   "id": "old.6-sibling-is-waited-for-again",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitTriesTest.aDeclineThatFailedIsMadeAgainWithNoSecondWaitForTheSibling"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "        isSiblingWaitedFor = true;\n",
     ""
    ]
   ]
  },
  {
   "id": "old.7-interrupt-gives-no-more-try",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitTriesTest.anInterruptBetweenTwoTriesStillGivesThePermitBack"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "return true; // One more",
     "return false; // One more"
    ]
   ]
  },
  {
   "id": "old.8-log-has-the-text-of-the-fault",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitTriesTest.aLivingWorkerTriesUntilThePermitEnds",
    "PermitTriesTest.aDrainedWorkerTriesUntilThePermitEnds"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "LOG.errorf(WithoutText.of(failure), ",
     "LOG.errorf(failure, "
    ]
   ]
  },
  {
   "id": "old.9-run-stays-active-between-two-tries",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitTriesTest.theRunIsNotActiveBetweenTwoTries"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunWorker.java",
     "finally {active.leave(request.runId());}",
     "finally {}"
    ]
   ]
  },
  {
   "id": "old.10-wait-does-not-double",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitSiblingTimeTest.theWaitDoublesWithEachPermitThatCameBack",
    "PermitSiblingTimeTest.theWaitIsAtMostHalfOfWhatIsLeftOfThePermit"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "multipliedBy(1L << doubled)",
     "multipliedBy(1L)"
    ]
   ]
  },
  {
   "id": "old.11-wait-has-no-bound",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitSiblingTimeTest.theWaitIsAtMostHalfOfWhatIsLeftOfThePermit"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "endsAt).dividedBy(2)",
     "endsAt).dividedBy(1)"
    ]
   ]
  },
  {
   "id": "old.12-stop-has-more-than-the-first-wait",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitSiblingTimeTest.aStoppingWorkerHasNoTimeForMoreThanTheFirstWait"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "        if (worker.registry.isStopping()) {\n            Duration halfOfTheStop = worker.deadline.timeLeft().dividedBy(2);\n            return shorter(PermitHandBack.SIBLING_FIRST, shorter(half, halfOfTheStop));\n        }\n",
     ""
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "left = worker.registry.isStopping() ? Duration.ZERO : ",
     "left = "
    ]
   ]
  },
  {
   "id": "old.13-stop-does-not-end-a-long-wait",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitSiblingTimeTest.aStopEndsALongWait"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "left = worker.registry.isStopping() ? Duration.ZERO : ",
     "left = "
    ]
   ]
  },
  {
   "id": "old.14-silent-store-counts-too",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitSiblingTimeTest.aPermitThatCameBackForASilentStoreChangesNothing"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/DeclinedRows.java",
     "AND cause=?)",
     "AND (cause=? OR cause IS NULL))"
    ]
   ]
  },
  {
   "id": "old.15-claims-however-late-after-a-fault",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitTooLateTest.aPermitThatAFaultLeftTooShortGoesBack",
    "PermitTooLateTest.aLivingSiblingHasTheFirstWordForItToo"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "hasFailed && !Instant",
     "false && !Instant"
    ]
   ]
  },
  {
   "id": "old.17-too-late-is-not-given-back",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitTooLateTest.aPermitThatAFaultLeftTooShortGoesBack"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "(isTooLate() || worker.registry.isStopping())",
     "(worker.registry.isStopping())"
    ]
   ]
  },
  {
   "id": "old.18-fault-has-no-cause-of-its-own",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitTooLateTest.aPermitThatAFaultLeftTooShortGoesBack",
    "PermitTriesTest.aDrainedWorkerGivesThePermitBackAfterAListThatFailed"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "hasFailed ? RunWorkStoreUnavailable.FAULT_BEFORE_THE_CLAIM : ",
     ""
    ]
   ]
  },
  {
   "id": "old.19-fault-counts-for-the-longer-wait",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitSiblingTimeTest.aPermitThatCameBackAfterAFaultChangesNothing"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/DeclinedRows.java",
     "AND cause=?)",
     "AND (cause=? OR cause='fault_before_the_claim'))"
    ]
   ]
  },
  {
   "id": "old.20-answer-is-asked-for-in-each-try",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitTooLateTest.aLongFaultIsLoggedAtItsStartAndAtItsEnd"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunWorker.java",
     "finally {active.leave(request.runId());}",
     "finally {active.leave(request.runId());answers.keep(request.runId());}"
    ]
   ]
  },
  {
   "id": "old.21-answer-is-not-kept",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitTriesTest.nothingIsTriedAgainOnceAPublisherWasAskedFor",
    "PermitDuringTheStopTest.aGiveBackThatFailsLeavesTheClaimToALivingWorker"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunWorker.java",
     "tries.keepAnswer();handBacks.ends(held);",
     "handBacks.ends(held);"
    ]
   ]
  },
  {
   "id": "old.22-each-failure-is-logged",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest",
   "expect": [
    "PermitTooLateTest.aLongFaultIsLoggedAtItsStartAndAtItsEnd"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "if (isFirst) {",
     "if (true) {"
    ]
   ]
  }
 ]
};

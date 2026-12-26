export const G={
 "r2": [
  {
   "id": "r2.1-turns-have-no-bound",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTurnsTest.aPermitWaitsInHandForItsTurn"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTurns.java",
     "return taken.size() < AT_ONCE && taken.add(permit);",
     "return taken.add(permit);"
    ]
   ]
  },
  {
   "id": "r2.2-stop-does-not-end-the-wait",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTurnsTest.aStopGivesAPermitBackThatWaitsForItsTurn"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "!worker.registry.isStopping() && Instant.now().isBefore(last)",
     "Instant.now().isBefore(last)"
    ]
   ]
  },
  {
   "id": "r2.3-end-of-the-permit-does-not-end-the-wait",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTurnsTest.theWaitForATurnEndsWithThePermit"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "isGoingBack ? endsAt : lateFrom;",
     "endsAt;"
    ]
   ]
  },
  {
   "id": "r2.4-permit-that-outlives-the-limit-is-kept",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTooLateTest.aPermitThatOutlivesItsTriesGoesBack"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "Instant.now().isBefore(request.permit().expiresAt())",
     "Instant.now().isBefore(endsAt)"
    ]
   ]
  },
  {
   "id": "r2.5-long-wait-is-no-lost-time",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTurnsTest.aPermitWhoseTurnCameTooLateGoesBack"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "        hasLostTime |= !isGoingBack;\n",
     ""
    ]
   ]
  },
  {
   "id": "r2.6-turn-is-kept-between-two-tries",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTurnsTest.aPermitHasNoTurnWhileItOnlyWaits"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "        } finally {\n            worker.handBacks.turns.end(holder);\n        }",
     "        } finally {\n        }"
    ]
   ]
  },
  {
   "id": "r2.7-turn-is-kept-during-the-sibling-wait",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTurnsTest.aPermitHasNoTurnWhileItOnlyWaits"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "                worker.handBacks.turns.end(holder);\n                worker.handBacks.pause",
     "                worker.handBacks.pause"
    ]
   ]
  },
  {
   "id": "r2.8-turn-is-kept-while-the-publisher-works",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTurnsTest.aPermitHasNoTurnWhileItsPublisherWorks"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitHandBack.java",
     "        turns.end(permit);\n",
     ""
    ]
   ]
  },
  {
   "id": "r2.9-last-one-goes-first",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTurnsTest.turnsAreGivenInTheOrderOfArrival"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTurns.java",
     "waiting.addLast(permit);",
     "waiting.addFirst(permit);"
    ]
   ]
  },
  {
   "id": "r2.10-permit-with-no-thread-is-not-let-go",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitThreadTest.aPermitWithNoThreadIsNotInHand",
    "PermitThreadTest.aPermitOfADrainedWorkerWithNoThreadHoldsNoStop",
    "PermitThreadTest.anUnsentAnswerOfARunWhosePermitHasNoThreadIsKept"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/RunControlListener.java",
     "            permit.drop();\n",
     ""
    ]
   ]
  },
  {
   "id": "r2.11-stop-waits-for-it",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitThreadTest.aPermitWithNoThreadIsNotInHand",
    "PermitThreadTest.aPermitOfADrainedWorkerWithNoThreadHoldsNoStop"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitHandBack.java",
     "ends(tries.holder());",
     ""
    ]
   ]
  },
  {
   "id": "r2.12-its-unsent-answer-is-lost",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitThreadTest.anUnsentAnswerOfARunWhosePermitHasNoThreadIsKept"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitHandBack.java",
     "tries.keepAnswer();",
     ""
    ]
   ]
  },
  {
   "id": "r2.13-late-claim-does-not-end",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTooLateTest.aClaimWhoseAnswerCameTooLateGoesBack",
    "PermitTooLateTest.aLateClaimThatCannotGoBackGivesItsLeaseBack"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunWorker.java",
     "if(handBacks.endsAfterTheClaim(tries))return false;",
     "if(handBacks.gaveBack(tries) && registry.isStopping())return false;"
    ]
   ]
  },
  {
   "id": "r2.14-late-claim-has-no-cause-of-a-fault",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTooLateTest.aClaimWhoseAnswerCameTooLateGoesBack"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitHandBack.java",
     "worker.leases.ownerId(), tries.causeOfReturn());",
     "worker.leases.ownerId(), dev.codespire.contract.event.RunWorkStoreUnavailable.PUBLISHER_NOT_READY);"
    ]
   ]
  },
  {
   "id": "r2.15-publisher-after-a-takeover",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTooLateTest.aLateClaimThatAnotherWorkerTookOverIsLeftAlone"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitHandBack.java",
     "if (tries.mayClaim()) {",
     "if (true) {"
    ]
   ]
  },
  {
   "id": "r2.16-turn-is-kept-while-a-check-ends",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTurnsTest.aPermitHasNoTurnWhileItsClaimWaitsForACheck"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "        worker.handBacks.turns.end(holder); // Others may use it meanwhile.\n",
     ""
    ]
   ]
  },
  {
   "id": "r2.17-turn-is-not-taken-again",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTurnsTest.aPermitHasNoTurnWhileItsClaimWaitsForACheck"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "return wait.getAsBoolean() && hasTurn();",
     "return wait.getAsBoolean();"
    ]
   ]
  },
  {
   "id": "r2.18-late-claim-with-a-lost-answer-is-only-let-go",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTooLateTest.aLateClaimWhoseAnswerWasLostGoesBack"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunWorker.java",
     "{tries.failed();handBacks.givesUp(tries);}",
     "handBacks.letGo(request.runId());"
    ]
   ]
  },
  {
   "id": "r2.19-lost-answer-is-no-fault",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTooLateTest.aLateClaimWhoseAnswerWasLostGoesBack"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunWorker.java",
     "{tries.failed();handBacks.givesUp(tries);}",
     "handBacks.givesUp(tries);"
    ]
   ]
  },
  {
   "id": "r2.20-give-back-is-made-once",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTooLateTest.aGiveBackThatFailsOnceIsMadeAgain",
    "PermitTooLateTest.aLateClaimThatCannotGoBackGivesItsLeaseBack"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitHandBack.java",
     "MORE_GIVE_BACKS = 2;",
     "MORE_GIVE_BACKS = 0;"
    ]
   ]
  },
  {
   "id": "r2.21-reason-is-not-in-the-log",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTurnsTest.aPermitWhoseTurnCameTooLateGoesBack",
    "PermitTurnsTest.theWaitForATurnEndsWithThePermit"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "        LOG.warnf(\"run %s: its permit waited too long for the permits before it; %s\", runId,\n                isGoingBack ? \"it could not go back\" : \"it goes back unused\");\n",
     ""
    ]
   ]
  },
  {
   "id": "r2.22-claim-of-another-try-goes-back",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitOwnClaimTest.aLateTryDoesNotGiveBackWhatARecoveryPublished",
    "PermitOwnClaimTest.aStopDoesNotGiveBackWhatARecoveryPublished"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitHandBack.java",
     "!tries.isClaimOwn() || ",
     ""
    ]
   ]
  },
  {
   "id": "r2.23-earlier-claim-is-not-forgotten",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitOwnClaimTest.aLateTryDoesNotGiveBackWhatARecoveryPublished",
    "PermitOwnClaimTest.aStopDoesNotGiveBackWhatARecoveryPublished"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkPublicationClaims.java",
     "tries.ownsTheClaim(isOwn);",
     "if (isOwn) tries.ownsTheClaim(true);"
    ]
   ]
  },
  {
   "id": "r2.24-lost-answer-of-the-commit-is-no-own-claim",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitOwnClaimTest.aCommitWhoseAnswerIsLostTooLateGoesBack"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkPublicationClaims.java",
     "            isCommitting = true;\n",
     ""
    ]
   ]
  }
 ],
 "old": [
  {
   "id": "r1.1-claim-has-the-whole-life-after-a-fault",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTooLateTest.aSecondTryThatIsSlowItselfClaimsNothing"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "return hasLostTime ? lateFrom : request.permit().expiresAt();",
     "return request.permit().expiresAt();"
    ]
   ]
  },
  {
   "id": "r1.2-first-try-has-half-of-the-life",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTooLateTest.aFirstTryThatWorksPublishesHoweverLateItIs"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "return hasLostTime ? lateFrom : request.permit().expiresAt();",
     "return lateFrom;"
    ]
   ]
  },
  {
   "id": "r1.3-permits-use-the-shared-pool",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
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
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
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
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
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
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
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
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitThreadTest.aStopWaitsForAPermitOfADrainedWorkerBeforeItsThreadBegins"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitHandBack.java",
     "            begins(tries);\n            return new TakenPermit(",
     "            return new TakenPermit("
    ]
   ]
  },
  {
   "id": "r1.12-decline-without-a-look-at-the-stop",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitSiblingTimeTest.nothingIsDeclinedWhenTheStopIsOverAfterTheWait"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitHandBack.java",
     "tries.hasTurn() && tries.isStopTimeLeft() && worker",
     "tries.hasTurn() && worker"
    ]
   ]
  },
  {
   "id": "r1.14-failed-claim-is-no-fault",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitDuringTheStopTest.aClaimThatFailedInTheStopLeavesNoPermitWithoutAnAnswer"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunWorker.java",
     "            tries.failed();\n            return false; // A build",
     "            return false; // A build"
    ]
   ]
  },
  {
   "id": "old.1-living-worker-tries-once",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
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
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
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
   "id": "old.6-sibling-is-waited-for-again",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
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
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTriesTest.anInterruptBetweenTwoTriesStillGivesThePermitBack"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "return isInterruptedInThePause() || isTimeLeft();",
     "return !isInterruptedInThePause() && isTimeLeft();"
    ]
   ]
  },
  {
   "id": "old.8-log-has-the-text-of-the-fault",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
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
   "id": "old.12-stop-has-more-than-the-first-wait",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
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
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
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
   "id": "old.15-claims-however-late-after-a-fault",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTooLateTest.aPermitThatAFaultLeftTooShortGoesBack",
    "PermitTooLateTest.aLivingSiblingHasTheFirstWordForItToo"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "hasLostTime && !Instant",
     "false && !Instant"
    ]
   ]
  },
  {
   "id": "old.17-too-late-is-not-given-back",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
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
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTooLateTest.aPermitThatAFaultLeftTooShortGoesBack",
    "PermitTriesTest.aDrainedWorkerGivesThePermitBackAfterAListThatFailed"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "hasLostTime ? RunWorkStoreUnavailable.FAULT_BEFORE_THE_CLAIM : ",
     ""
    ]
   ]
  },
  {
   "id": "old.22-each-failure-is-logged",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest --tests *.PermitTooLateTest --tests *.PermitDuringTheStopTest --tests *.PermitThreadTest --tests *.PermitsOnTheControlChannelTest --tests *.PermitTurnsTest --tests *.PermitOwnClaimTest",
   "expect": [
    "PermitTooLateTest.aLongFaultIsLoggedAtItsStartAndAtItsEnd"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "if (!isFaultLogged) {",
     "if (true) {"
    ]
   ]
  }
 ]
};

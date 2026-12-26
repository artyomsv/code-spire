export const G={
 "late-1": [
  {
   "id": "766.1-any-send-is-the-last",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedLateIT",
   "expect": [
    "WorkMisplacedLateIT.aSecondAnswerDoesNotTouchABuildThatWasSentAgain",
    "WorkMisplacedLateIT.theAnswerToTheFirstSendDoesNotFailTheRunOfTheSecond"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunSends.java",
     "OR started_at = CAST(? AS timestamptz))",
     "OR (CAST(? AS timestamptz) IS NOT NULL OR TRUE))"
    ]
   ]
  },
  {
   "id": "766.2-no-moment-fits-no-send",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedLateIT",
   "expect": [
    "WorkMisplacedLateIT.anAnswerWithoutAMomentCountsForEverySend"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunSends.java",
     "(CAST(? AS timestamptz) IS NULL OR started_at = CAST(? AS timestamptz))",
     "(started_at = CAST(? AS timestamptz))"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunSends.java",
     "            ps.setTimestamp(4, at);\n            ps.setArray(5,",
     "            ps.setArray(4,"
    ]
   ]
  },
  {
   "id": "766.3-launch-knows-no-work",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedLateIT",
   "expect": [
    "WorkMisplacedLateIT.theAnswerToTheFirstSendDoesNotFailTheRunOfTheSecond"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunLaunch.java",
     "        if (!(command instanceof RunCommand.ExecuteWorkRun work)) {\n",
     "        if (true) {\n            return false;\n        }\n        if (!(command instanceof RunCommand.ExecuteWorkRun work)) {\n"
    ]
   ]
  },
  {
   "id": "766.4-command-has-no-moment",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedLateIT",
   "expect": [
    "WorkMisplacedLateIT.aSecondAnswerDoesNotTouchABuildThatWasSentAgain"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkRunDispatcher.java",
     "prepared.command().sentAt(sent)",
     "prepared.command()"
    ]
   ]
  },
  {
   "id": "766.5-answer-has-no-moment",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedLateIT",
   "expect": [
    "WorkMisplacedLateIT.aSecondAnswerDoesNotTouchABuildThatWasSentAgain"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkMisplaced.java",
     "given.dispatchedAt()",
     "null"
    ]
   ]
  },
  {
   "id": "766.6-any-claim-is-settled",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedLateIT",
   "expect": [
    "WorkMisplacedLateIT.theAnswerToTheFirstSendDoesNotSettleTheClaimOfTheSecond"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkRunDispatcher.java",
     " AND r.started_at=?\")",
     " \")"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkRunDispatcher.java",
     "ps.setTimestamp(4,Timestamp.from(claimed.command().dispatchedAt()));",
     ""
    ]
   ]
  }
 ],
 "late-2": [
  {
   "id": "766.7-any-check-is-settled",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedLateIT",
   "expect": [
    "WorkMisplacedLateIT.theAnswerToTheFirstSendOfACheckDoesNotSettleTheSecond"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkVerifyDispatcher.java",
     " AND expires_at=?\")",
     " \")"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkVerifyDispatcher.java",
     "            ps.setTimestamp(4, Timestamp.from(claimed.command().expiresAt()));\n",
     ""
    ]
   ]
  },
  {
   "id": "766.8a-same-number-too-MUST-SURVIVE",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedLateIT",
   "expect": [],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunPlaces.java",
     "r.held_host_order < ?",
     "r.held_host_order <= ?"
    ]
   ]
  },
  {
   "id": "766.8b-older-wins",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedLateIT",
   "expect": [
    "WorkMisplacedLateIT.anOlderPlaceNeverReplacesALaterOne"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunPlaces.java",
     "r.held_host_order < ?",
     "r.held_host_order >= ?"
    ]
   ]
  },
  {
   "id": "766.9-order-is-not-kept",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedLateIT",
   "expect": [
    "WorkMisplacedLateIT.anOlderPlaceNeverReplacesALaterOne",
    "WorkMisplacedLateIT.theSamePlaceSeenLaterCountsAsLater"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunPlaces.java",
     ", held_host_order = ? FROM",
     " FROM"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunPlaces.java",
     "            ps.setObject(3, said.placeOrder(), Types.BIGINT);\n            ps.setObject(4, said.placeOrder(), Types.BIGINT);\n",
     "            ps.setObject(3, said.placeOrder(), Types.BIGINT);\n"
    ]
   ]
  },
  {
   "id": "766.10-same-place-is-not-kept",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedLateIT",
   "expect": [
    "WorkMisplacedLateIT.theSamePlaceSeenLaterCountsAsLater"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunPlaces.java",
     "(r.held_host_order IS NULL OR r.held_host_order < ?)",
     "(r.held_host_order IS NULL OR r.held_host_order < ?) AND r.held_host IS DISTINCT FROM ?"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunPlaces.java",
     "            ps.setObject(4, said.placeOrder(), Types.BIGINT);\n",
     "            ps.setObject(4, said.placeOrder(), Types.BIGINT);\n            ps.setString(5, said.place());\n"
    ]
   ]
  },
  {
   "id": "766.11-no-order-yet-is-never-corrected",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedLateIT",
   "expect": [
    "WorkMisplacedLateIT.workersThatGiveNoOrderCorrectEachOtherAsBefore",
    "WorkMisplacedLateIT.anOlderPlaceNeverReplacesALaterOne"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunPlaces.java",
     "(r.held_host_order IS NULL OR r.held_host_order < ?)",
     "(r.held_host_order < ?)"
    ]
   ]
  }
 ],
 "wait": [
  {
   "id": "766.12-check-goes-where-the-pass-saw",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryNarrowedPlaceIT --tests *.WorkHostBackIT --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT",
   "expect": [
    "FactoryNarrowedPlaceIT.theClaimAsksForTheHostOfNow",
    "FactoryNarrowedPlaceIT.theCheckGoesToTheHostOfNowAlthoughTheOtherHasMoreRoom"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkVerifyDispatcher.java",
     "turn.at(WorkStarts.hostsOf(c, command.runId()))",
     "turn"
    ]
   ]
  },
  {
   "id": "766.13-always-away",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryNarrowedPlaceIT --tests *.WorkHostBackIT --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT",
   "expect": [
    "WorkHostBackIT.theCheckOfAHostThatIsBackIsNotEnded",
    "WorkHostBackIT.theStepOfAHostThatIsBackIsNotEnded",
    "WorkHostBackIT.theRetryOfAHostThatIsBackKeepsItsStart",
    "WorkHostBackIT.aPlaceThatWasCorrectedMeanwhileCounts"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "        if (!now.isGated()) {\n            return true;\n",
     "        if (true) {\n            return true;\n"
    ]
   ]
  },
  {
   "id": "766.14-check-ends-without-a-look",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryNarrowedPlaceIT --tests *.WorkHostBackIT --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT",
   "expect": [
    "WorkHostBackIT.theCheckOfAHostThatIsBackIsNotEnded",
    "WorkHostBackIT.aPlaceThatWasCorrectedMeanwhileCounts"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "whileStillAway(CHECKS, check, c",
     "always(check, c"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "    private void whileStillAway(Waiting kind,",
     "    private void always(Row row, End end) {\n        QuarkusTransaction.requiringNew().run(() -> {\n            try (Connection c = dataSource.getConnection()) {\n                WorkItemTransitions.lockItem(c, row.itemId());\n                end.on(c);\n            } catch (SQLException failure) {\n                throw WorkSourceRegistry.database(failure);\n            }\n        });\n    }\n\n    private void whileStillAway(Waiting kind,"
    ]
   ]
  },
  {
   "id": "766.15-build-ends-without-a-look",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryNarrowedPlaceIT --tests *.WorkHostBackIT --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT",
   "expect": [
    "WorkHostBackIT.theStepOfAHostThatIsBackIsNotEnded",
    "WorkHostBackIT.theRetryOfAHostThatIsBackKeepsItsStart"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "whileStillAway(BUILDS, build, c",
     "always(build, c"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "    private void whileStillAway(Waiting kind,",
     "    private void always(Row row, End end) {\n        QuarkusTransaction.requiringNew().run(() -> {\n            try (Connection c = dataSource.getConnection()) {\n                WorkItemTransitions.lockItem(c, row.itemId());\n                end.on(c);\n            } catch (SQLException failure) {\n                throw WorkSourceRegistry.database(failure);\n            }\n        });\n    }\n\n    private void whileStillAway(Waiting kind,"
    ]
   ]
  },
  {
   "id": "766.16-never-away",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryNarrowedPlaceIT --tests *.WorkHostBackIT --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT",
   "expect": [
    "WorkHostWaitIT.aCheckEndsAsCouldNotRunAfterTheLimit",
    "WorkHostWaitIT.aLaterStepAsksAPersonAndARetryWaitsForTheHostAgain"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "        if (!now.isGated()) {\n            return true;\n",
     "        if (true) {\n            return false;\n"
    ]
   ]
  },
  {
   "id": "766.17-no-worker-is-back",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryNarrowedPlaceIT --tests *.WorkHostBackIT --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT",
   "expect": [
    "WorkGivenBackAgainIT.itEndsAfterTheLimitToo"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "        if (!now.isGated()) {\n            return true;\n",
     "        if (!now.isGated()) {\n            return false;\n"
    ]
   ]
  }
 ],
 "quick": [
  {
   "id": "766.18-a-row-takes-no-slot",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueLineTest",
   "expect": [
    "FactoryQueueLineTest.twoPlacesThatNeedTheSameSlotDoNotBothGo",
    "FactoryQueueLineTest.aRowForAnyHostTakesTheSlotOfTheOnlyWorker"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueueView.java",
     ".afterOneFor(row.place())",
     ""
    ]
   ]
  },
  {
   "id": "766.19-later-needs-are-not-seen",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueLineTest",
   "expect": [
    "FactoryQueueLineTest.aRowForAnyHostLeavesTheSlotThatALaterRowNeeds"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueueView.java",
     ".besides(waiting)",
     ""
    ]
   ]
  },
  {
   "id": "766.26a-base-tip",
   "tests": ":spire-contract:test --rerun --tests *.BuildStoreMessagesTest",
   "expect": [
    "BuildStoreMessagesTest.aBuildKeepsTheMomentOfItsSendThroughEveryRebuild"
   ],
   "edits": [
    [
     "spire-contract/src/main/java/dev/codespire/contract/command/RunCommand.java",
     "work,tip,checkpointRequired,emptyAllowed,store,startStore,dispatchedAt);",
     "work,tip,checkpointRequired,emptyAllowed,store,startStore,null);"
    ]
   ]
  },
  {
   "id": "766.26b-execution",
   "tests": ":spire-contract:test --rerun --tests *.BuildStoreMessagesTest",
   "expect": [
    "BuildStoreMessagesTest.aBuildKeepsTheMomentOfItsSendThroughEveryRebuild"
   ],
   "edits": [
    [
     "spire-contract/src/main/java/dev/codespire/contract/command/RunCommand.java",
     "next.startFromRunId()==null?null:startStore,dispatchedAt);",
     "next.startFromRunId()==null?null:startStore,null);"
    ]
   ]
  },
  {
   "id": "766.26c-requiring",
   "tests": ":spire-contract:test --rerun --tests *.BuildStoreMessagesTest",
   "expect": [
    "BuildStoreMessagesTest.aBuildKeepsTheMomentOfItsSendThroughEveryRebuild"
   ],
   "edits": [
    [
     "spire-contract/src/main/java/dev/codespire/contract/command/RunCommand.java",
     "mergedBaseTip,true,emptyAllowed,store,startStore,dispatchedAt);",
     "mergedBaseTip,true,emptyAllowed,store,startStore,null);"
    ]
   ]
  },
  {
   "id": "766.26d-allowing-empty",
   "tests": ":spire-contract:test --rerun --tests *.BuildStoreMessagesTest",
   "expect": [
    "BuildStoreMessagesTest.aBuildKeepsTheMomentOfItsSendThroughEveryRebuild"
   ],
   "edits": [
    [
     "spire-contract/src/main/java/dev/codespire/contract/command/RunCommand.java",
     "checkpointRequired,true,store,startStore,dispatchedAt);",
     "checkpointRequired,true,store,startStore,null);"
    ]
   ]
  },
  {
   "id": "766.26e-store",
   "tests": ":spire-contract:test --rerun --tests *.BuildStoreMessagesTest",
   "expect": [
    "BuildStoreMessagesTest.aBuildKeepsTheMomentOfItsSendThroughEveryRebuild"
   ],
   "edits": [
    [
     "spire-contract/src/main/java/dev/codespire/contract/command/RunCommand.java",
     "emptyAllowed,selected,startStore,dispatchedAt);",
     "emptyAllowed,selected,startStore,null);"
    ]
   ]
  },
  {
   "id": "766.26f-start-store",
   "tests": ":spire-contract:test --rerun --tests *.BuildStoreMessagesTest",
   "expect": [
    "BuildStoreMessagesTest.aBuildKeepsTheMomentOfItsSendThroughEveryRebuild"
   ],
   "edits": [
    [
     "spire-contract/src/main/java/dev/codespire/contract/command/RunCommand.java",
     "emptyAllowed,store,holder,dispatchedAt);",
     "emptyAllowed,store,holder,null);"
    ]
   ]
  },
  {
   "id": "766.27-ui-has-no-delivery-reasons",
   "tests": "set -o pipefail; cd spire-ui && NO_COLOR=1 npx vitest run src/components/work-items/DeliveryEvidence.test.tsx --reporter=verbose 2>&1 | sed -E 's/^ *✓/PASS/; s/^ *×/FAIL/'",
   "expect": [
    "says that the build store gives no answer"
   ],
   "edits": [
    [
     "spire-ui/src/components/work-items/workReasons.ts",
     " ...DELIVERY_REASONS,",
     ""
    ]
   ]
  }
 ],
 "worker": [
  {
   "id": "766.20-unread-leaves-the-consumer",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.HeldPlacesTest",
   "expect": [
    "HeldElsewhereFaultTest.theRightHostDoesTheCommandWhenTheDatabaseAnswersAgain",
    "HeldElsewhereFaultTest.theWrongHostGivesItBackWhenTheDatabaseAnswersAgain",
    "HeldElsewhereFaultTest.aDrainOrAStopEndsTheTriesAndLeavesTheCommand"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "            } catch (Unread failure) {\n",
     "            } catch (Unread failure) {\n                if (true) {\n                    throw failure;\n                }\n"
    ]
   ]
  },
  {
   "id": "766.21-unread-is-taken",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.HeldPlacesTest",
   "expect": [
    "HeldElsewhereFaultTest.theWrongHostGivesItBackWhenTheDatabaseAnswersAgain"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "            } catch (Unread failure) {\n",
     "            } catch (Unread failure) {\n                if (true) {\n                    return false;\n                }\n"
    ]
   ]
  },
  {
   "id": "766.22-drain-is-not-seen",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.HeldPlacesTest",
   "expect": [
    "HeldElsewhereFaultTest.aDrainOrAStopEndsTheTriesAndLeavesTheCommand"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "                if (isLeaving()) {\n                    return true;",
     "                if (registry.isStopping() || !StoredBuilds.isRested(pause)) {\n                    return true;"
    ]
   ]
  },
  {
   "id": "766.23-answer-names-no-send",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.HeldPlacesTest",
   "expect": [
    "HeldElsewhereTest.theAnswerSaysToWhichSendOfAStepItBelongs"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "build.dispatchedAt()",
     "null"
    ]
   ]
  },
  {
   "id": "766.24a-answer-has-no-order",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.HeldPlacesTest",
   "expect": [
    "HeldPlacesTest.eachLaterLookHasAHigherNumber"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "need.dispatchedAt(), row.order()",
     "need.dispatchedAt(), null"
    ]
   ]
  },
  {
   "id": "766.24b-sweep-has-no-order",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.HeldPlacesTest",
   "expect": [
    "HeldPlacesTest.eachLaterLookHasAHigherNumber"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     ".inOrder(build.order())",
     ""
    ]
   ]
  },
  {
   "id": "766.25-drop-is-not-said-again",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.HeldPlacesTest",
   "expect": [
    "HeldPlacesTest.twoHostsNeverSayTwoThingsAboutOneBuild"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     "return new Told(place, build.isDropped()).equals(told.get(build.runId()));",
     "Told last = told.get(build.runId());\n        return last != null && last.place().equals(place);"
    ]
   ]
  }
 ],
 "old-worker-1": [
  {
   "id": "4.3-acknowledged-first",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "        if (isSent(answer.orElseThrow())) {\n            RunExecution.ack(message);\n        }\n",
     "        RunExecution.ack(message);\n        isSent(answer.orElseThrow());\n"
    ]
   ],
   "expect": [
    "isNotAcknowledgedBeforeTheBrokerHasTheAnswer"
   ]
  },
  {
   "id": "4.4-acknowledged-unsent",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "        if (isSent(answer.orElseThrow())) {\n            RunExecution.ack(message);\n        }\n",
     "        isSent(answer.orElseThrow());\n        RunExecution.ack(message);\n"
    ]
   ],
   "expect": [
    "aDrainLeavesTheCommandToTheNextWorker"
   ]
  },
  {
   "id": "4.5-drain-is-not-asked",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "hand.isDraining() || ",
     ""
    ]
   ],
   "expect": [
    "aDrainLeavesTheCommandToTheNextWorker"
   ]
  },
  {
   "id": "4.6-stopping-worker-answers",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "while (!registry.isStopping()) {",
     "while (!registry.isStopping() || true) {"
    ]
   ],
   "expect": [
    "HeldElsewhereTest.aStoppingWorkerAsksAndAnswersNothing"
   ]
  },
  {
   "id": "4.7-claimed-goes-back",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "isTaken(need, slot) || ",
     ""
    ]
   ],
   "expect": [
    "aClaimedCommandIsNotGivenBackAgain"
   ]
  },
  {
   "id": "4.14a-released-has-a-place",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     " AND released_at IS NULL",
     ""
    ]
   ],
   "expect": [
    "aReleasedBuildIsStillMissing"
   ]
  }
 ],
 "old-worker-2": [
  {
   "id": "4.14b-release-pending-has-a-place",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     " AND NOT release_pending",
     ""
    ]
   ],
   "expect": [
    "aReleasedBuildIsStillMissing"
   ]
  },
  {
   "id": "4.15-permit-is-declined-again",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "        if (isSaidBefore(request.runId())) {\n            return true;\n        }\n",
     ""
    ]
   ],
   "expect": [
    "aPermitForSuchABuildIsDeclinedOnceAndThenLeftToItsHost"
   ]
  },
  {
   "id": "4.16-declined-before-the-report",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "        if (!results.report(answer.orElseThrow())) {\n",
     "        declined.decline(request, RunWorkStoreUnavailable.HELD_ELSEWHERE);\n        if (!results.report(answer.orElseThrow())) {\n"
    ]
   ],
   "expect": [
    "aPermitIsNotDeclinedBeforeTheBrokerHasThePlace"
   ]
  },
  {
   "id": "4.17-publishing-is-answered",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     ".filter(Row::isReady)",
     ""
    ]
   ],
   "expect": [
    "aBuildThatIsBeingPublishedIsNotAnswered"
   ]
  },
  {
   "id": "4.18-permit-is-claimed",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunWorker.java",
     "!elsewhere.isLeftToItsHost(request) && ",
     ""
    ]
   ],
   "expect": [
    "aPermitForSuchABuildIsDeclinedOnceAndThenLeftToItsHost"
   ]
  },
  {
   "id": "4.30-silent-runtime-throws",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "                    row.host());\n            return false;",
     "                    row.host());\n            throw unanswered;"
    ]
   ],
   "expect": [
    "aDaemonThatDoesNotSayWhetherTheBuildIsHereGivesItBack"
   ]
  }
 ],
 "old-worker-3": [
  {
   "id": "4.31-stop-in-the-question",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "        if (registry.isStopping()) {\n            return true; // The stop may have cut the question to the store, and the answer would then name too few hosts.\n        }\n",
     ""
    ]
   ],
   "expect": [
    "aStopDuringTheQuestionToTheStoreNamesNoPlace"
   ]
  },
  {
   "id": "4.32-stop-in-the-question-of-a-permit",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "        if (registry.isStopping()) {\n            return true; // As in isGivenBack. The stop hands the permit back without a place.\n        }\n",
     ""
    ]
   ],
   "expect": [
    "aStopDuringTheQuestionToTheStoreNamesNoPlace"
   ]
  },
  {
   "id": "4.33-stop-goes-on-trying",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "registry.isStopping() || hand",
     "hand"
    ]
   ],
   "expect": [
    "aStopLeavesTheCommandToTheNextWorker"
   ]
  },
  {
   "id": "4.34-cancelled-goes-back",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     " || isTaken(need, RunDispatcher.CANCEL_SLOT)",
     ""
    ]
   ],
   "expect": [
    "aCancelledStepIsAnsweredByAnyHost"
   ]
  },
  {
   "id": "4.35-check-without-its-end",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "check.expiresAt()",
     "null"
    ]
   ],
   "expect": [
    "aCheckGoesBackAndRunsOnTheRightHost"
   ]
  },
  {
   "id": "4.44-report-not-taken-is-an-answer",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "throw new IllegalStateException(\"The broker did not take the place of a finished build\");",
     "return true;"
    ]
   ],
   "expect": [
    "aPermitIsNotDeclinedBeforeTheBrokerHasThePlace",
    "aPermitWhosePlaceTheBrokerNeverTakesGoesBackWhenItGetsLate"
   ]
  }
 ],
 "old-worker-4": [
  {
   "id": "5.28-end-that-is-not-sent",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldPlacesTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     " AND ready_sent_at IS NOT NULL",
     ""
    ]
   ],
   "expect": [
    "aBuildWhoseEndIsNotSentIsNotNamed"
   ]
  },
  {
   "id": "5.30b-disk-place-is-this-host",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldPlacesTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     "return build.isOfThisHost() && !build.isLeftToItsHost() ? host.placeOf(build.isStored()) : host.id();",
     "return host.id();"
    ]
   ],
   "expect": [
    "twoHostsNeverSayTwoThingsAboutOneBuild"
   ]
  },
  {
   "id": "5.37-own-name-is-never-told",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldPlacesTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     "AND NOT release_pending ORDER BY",
     "AND NOT release_pending AND held_on<>? ORDER BY"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     "            ps.setString(3, host.arm());\n",
     "            ps.setString(3, host.arm());\n            ps.setString(4, host.id());\n"
    ]
   ],
   "expect": [
    "aHostThatGotItsOldNameBackSaysItAgain"
   ]
  },
  {
   "id": "5.39-broker-is-not-heard",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldPlacesTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     "        if (!results.report(new RunWorkHeldElsewhere(build.runId(), attempt, build.runId(), place, null).inOrder(build.order()))) {\n            return false;\n        }\n",
     "        results.report(new RunWorkHeldElsewhere(build.runId(), attempt, build.runId(), place, null).inOrder(build.order()));\n"
    ]
   ],
   "expect": [
    "aPlaceThatTheBrokerDidNotTakeIsSaidAgain"
   ]
  },
  {
   "id": "5.40-stored-is-of-each-host",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldPlacesTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     "build.isStored() && build.isDropped() && host",
     "build.isStored() && host"
    ]
   ],
   "expect": [
    "twoHostsNeverSayTwoThingsAboutOneBuild"
   ]
  }
 ],
 "old-misplaced": [
  {
   "id": "4.20-place-is-not-learned",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkMisplaced.java",
     "                sends.heldAt(given);\n",
     ""
    ]
   ],
   "expect": [
    "anOldRowLearnsItsPlace"
   ]
  },
  {
   "id": "4.21-broken-place-is-learned",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkMisplaced.java",
     "if (HostPlace.isValid(given.place())) {",
     "if (true) {"
    ]
   ],
   "expect": [
    "aBrokenPlaceIsNotStored"
   ]
  },
  {
   "id": "4.24-any-status-goes-back",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunSends.java",
     "\" AND status = ANY(?)\"",
     "\" AND (status = ANY(?) OR TRUE)\""
    ]
   ],
   "expect": [
    "aSecondMessageDoesNotTouchARunningBuild"
   ]
  },
  {
   "id": "4.25-another-cause",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunSends.java",
     "+ FactoryRunProjection.DISPATCH_FAILED + \"'",
     "+ \"RUNTIME_UNAVAILABLE\" + \"'"
    ]
   ],
   "expect": [
    "aBuildIsSentAgainWithTheSameRunId"
   ]
  },
  {
   "id": "4.26-only-queued",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunSends.java",
     "List.of(FactoryRunProjection.QUEUED, FactoryRunProjection.DISPATCH_UNCERTAIN)",
     "List.of(FactoryRunProjection.QUEUED)"
    ]
   ],
   "expect": [
    "workWhoseSendIsNotAnsweredYetGoesBackToo"
   ]
  },
  {
   "id": "4.38-keeps-the-first-start",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkRunDispatcher.java",
     "SET started_at=now(),work_item_id",
     "SET work_item_id"
    ]
   ],
   "expect": [
    "theWaitIsNoTimeThatTheItemWorked"
   ]
  },
  {
   "id": "4.39-waiting-build-is-not-cancelled",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/LiveRuns.java",
     "if (!cancels.isSentAgain(runId)) {",
     "if (true) {"
    ]
   ],
   "expect": [
    "aBuildThatWaitsToBeSentAgainCanBeCancelled"
   ]
  },
  {
   "id": "4.40-waiting-build-is-steered",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunResource.java",
     "        liveRuns.requireLive(runId, \"steered\");\n",
     "        if (!cancels.isSentAgain(runId)) {\n            liveRuns.requireLive(runId, \"steered\");\n        }\n"
    ]
   ],
   "expect": [
    "aBuildThatWaitsToBeSentAgainCanBeCancelled"
   ]
  }
 ],
 "old-hosts": [
  {
   "id": "3.13-target-of-any-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.SlotCountHostTest --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactorySlots.java",
     "return readers(place).max(",
     "return workers.stream().max("
    ]
   ],
   "expect": [
    "aRowForAHostGoesThereAlsoWhenAnotherOneHasMoreRoom"
   ]
  },
  {
   "id": "3.25-claim-does-not-ask-the-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.SlotCountHostTest --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkRunDispatcher.java",
     "claim.turn().at(starts.placeOf(c,history))",
     "claim.turn()"
    ]
   ],
   "expect": [
    "theClaimAsksForTheHostItself"
   ]
  },
  {
   "id": "3.35-wanted-slot-is-taken",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.SlotCountHostTest --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactorySlots.java",
     "                    .thenComparing(worker -> worker.free() == 0 || !isWanted(worker, place))\n",
     ""
    ]
   ],
   "expect": [
    "workForAnyHostLeavesTheSlotThatAWaitingRowNeeds"
   ]
  },
  {
   "id": "5.12-assembly-takes-a-held-build",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkDeliveryHostIT --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/WorkRunAssembly.java",
     "step==null && verifyHistory.canStartFrom(c,p)",
     "step==null && dev.codespire.orchestrator.work.WorkVerifyHistory.checkpointReadable(p.verification())"
    ]
   ],
   "expect": [
    "WorkHostWaitSingleBuildIT"
   ]
  },
  {
   "id": "5.17-delivery-asks-no-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkDeliveryHostIT --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkDeliveryReadiness.java",
     "hosts.mustWait(attempt, runId) || ",
     ""
    ]
   ],
   "expect": [
    "noPermitGoesToAHostThatIsAway"
   ]
  },
  {
   "id": "5.45-bell-without-the-delivery",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkDeliveryHostIT --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkAttentionRows.java",
     "for(DeliveryWait wait:DELIVERY_WAITS)deliveriesThatWait",
     "for(DeliveryWait wait:DELIVERY_WAITS)if(!WorkDeliveryHosts.REASON.equals(wait.reason()))deliveriesThatWait"
    ]
   ],
   "expect": [
    "noPermitGoesToAHostThatIsAway"
   ]
  }
 ],
 "old-wait-1": [
  {
   "id": "5.1-checks-do-not-end",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "        endChecks();\n",
     ""
    ]
   ],
   "expect": [
    "aCheckEndsAsCouldNotRunAfterTheLimit"
   ]
  },
  {
   "id": "5.2-builds-do-not-end",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "        each(rows(BUILDS.over(), limit.toSeconds()), this::endBuild);\n",
     ""
    ]
   ],
   "expect": [
    "aRetryStartsFromTheBaseWithTheNoteAndTheOldBuildIsReleased",
    "aLaterStepAsksAPerson"
   ]
  },
  {
   "id": "5.3-owed-is-not-told",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "        each(owed(), this::askAPerson);\n",
     ""
    ]
   ],
   "expect": [
    "aStepWhoseItemWasNotToldIsToldByTheNextPass"
   ]
  },
  {
   "id": "5.4-step-starts-without-its-start",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "if (WorkStepAssembly.buildsStep(item) && item.steps().chainRun().isPresent()) {",
     "if (false) {"
    ]
   ],
   "expect": [
    "aLaterStepAsksAPersonAndARetryWaitsForTheHostAgain"
   ]
  },
  {
   "id": "5.5-old-build-is-not-held",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "                    WorkRunHoldOutbox.holdRun(c, rs.getString(1));\n",
     ""
    ]
   ],
   "expect": [
    "aRetryStartsFromTheBase",
    "WorkHostWaitSingleBuildIT"
   ]
  },
  {
   "id": "5.6-clock-from-the-age",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "THEN now() END\"",
     "THEN created_at END\""
    ]
   ],
   "expect": [
    "WorkHostWaitIT.aLongLineBeforeTheAbsenceDoesNotCount"
   ]
  },
  {
   "id": "5.7-clock-is-never-cleared",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "(waits_for_host_since IS NULL) = (attempt_id = ANY(?))",
     "waits_for_host_since IS NULL AND attempt_id = ANY(?)"
    ]
   ],
   "expect": [
    "WorkHostWaitIT.aHostThatComesBackStartsTheClockAgain"
   ]
  }
 ],
 "old-wait-2": [
  {
   "id": "5.8-given-back-is-not-counted",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "(found.usage().isGated() ? awayIn(found) : givenBackIn(c, kind.givenBack())).toArray()",
     "awayIn(found).toArray()"
    ]
   ],
   "expect": [
    "WorkGivenBackAgainIT.itEndsAfterTheLimitToo"
   ]
  },
  {
   "id": "5.10-away-with-no-worker",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactorySlots.java",
     "!workers.isEmpty() && readers(place)",
     "readers(place)"
    ]
   ],
   "expect": [
    "withNobodyWhoTakesBuildsNothingEnds"
   ]
  },
  {
   "id": "5.24-goes-by-its-index",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueueView.java",
     "boolean goes = left.free(row.place()) > 0;",
     "boolean goes = index < usage.free();"
    ]
   ],
   "expect": [
    "theLineShowsThatOnlyTheRowWithoutRoomWaits"
   ]
  },
  {
   "id": "5.25-goes-without-its-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueueView.java",
     "boolean goes = left.free(row.place()) > 0;",
     "boolean goes = left.free() > 0;"
    ]
   ],
   "expect": [
    "theLineCountsTheRowsOfEachHost"
   ]
  },
  {
   "id": "5.26-line-never-says-away",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueueView.java",
     "return usage.isAway(place) ? HOST_AWAY : WAITING_FOR_SLOT;",
     "return WAITING_FOR_SLOT;"
    ]
   ],
   "expect": [
    "theLineSaysThatTheHostIsAwayAndNotFull"
   ]
  },
  {
   "id": "5.41-build-that-names-itself-goes-back",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkMisplaced.java",
     "!isAboutItself && ",
     ""
    ]
   ],
   "expect": [
    "aBuildThatNamesItselfDoesNotGoBack"
   ]
  },
  {
   "id": "5.43-run-does-not-say-why",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "        try (PreparedStatement ps = c.prepareStatement(\"UPDATE factory_run SET failure_detail = ?\"\n                + \" WHERE run_id = ? AND status = 'failed' AND failure_cause = 'DISPATCH_FAILED'\")) {\n            ps.setString(1, NOT_STARTED);\n            ps.setString(2, build.runId());\n            ps.executeUpdate();\n        }\n",
     ""
    ]
   ],
   "expect": [
    "aStepThatEndsAfterTheLimitSaysThatItWasNotStarted"
   ]
  },
  {
   "id": "5.44-verify-off-ends-nothing",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "        WorkItemTransitions.Outcome outcome = asked != null ? asked : transitions.complete(build.itemId(), nothingBought);\n",
     "        if (asked == null) {\n            return;\n        }\n        WorkItemTransitions.Outcome outcome = asked;\n"
    ]
   ],
   "expect": [
    "aLaterStepWithVerifySwitchedOffEndsItsItem"
   ]
  }
 ]
};

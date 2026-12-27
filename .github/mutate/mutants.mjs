export const G={
 "quick": [
  {
   "id": "763.1-half-the-limit",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.FullNodeWaitTest",
   "expect": [
    "FullNodeWaitTest.aRefusalCountsOnceItHasLasted"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/FullNodeWait.java",
     "nowNanos - since >= limit.toNanos();",
     "nowNanos - since >= limit.toNanos() / 2;"
    ]
   ]
  },
  {
   "id": "763.2-time-does-not-start-again",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.FullNodeWaitTest",
   "expect": [
    "FullNodeWaitTest.aRefusalThatPassedStartsTheTimeAgain"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/FullNodeWait.java",
     "            since = null;\n",
     ""
    ]
   ]
  },
  {
   "id": "763.5-every-refusal-is-a-full-node",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.FullNodeWaitTest",
   "expect": [
    "FullNodeWaitTest.aDiskThatNoNodeCanMountIsNotCalledAFullNode"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/FullNodeWait.java",
     "unplaced(pod).filter(message -> message.contains(TOO_LITTLE_OF_A_RESOURCE)\n                || message.contains(NO_POD_SLOT)).isPresent()",
     "unplaced(pod).isPresent()"
    ]
   ]
  },
  {
   "id": "763.37-moves-after-the-last-moment",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.FullNodeWaitTest --tests *.NodeSearchTest",
   "expect": [
    "FullNodeWaitTest.aRefusalThatIsRipeTooLateMovesNothing",
    "NodeSearchTest.aUnitDoesNotMoveWhenTheTimeIsNearlyOver"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/FullNodeWait.java",
     "return isRipe && lastMoment - nowNanos >= 0 ?",
     "return isRipe ?"
    ]
   ]
  },
  {
   "id": "763.41-no-pod-slot-is-not-named",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.FullNodeWaitTest",
   "expect": [
    "FullNodeWaitTest.aNodeWithNoPodSlotIsNamedInWordsToo"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/FullNodeWait.java",
     "message.contains(TOO_LITTLE_OF_A_RESOURCE)\n                || message.contains(NO_POD_SLOT))",
     "message.contains(TOO_LITTLE_OF_A_RESOURCE))"
    ]
   ]
  },
  {
   "id": "763.42-refusal-without-words-is-none",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.FullNodeWaitTest",
   "expect": [
    "FullNodeWaitTest.aRefusalWithNoWordsCountsToo"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/FullNodeWait.java",
     ".map(condition -> condition.getMessage() == null ? UNSCHEDULABLE : condition.getMessage())",
     ".map(PodCondition::getMessage)"
    ]
   ]
  },
  {
   "id": "763.8-moves-with-no-time-left",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest",
   "expect": [
    "NodeSearchTest.aUnitDoesNotMoveWhenTheTimeIsNearlyOver"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "return end - shortened(FullNodeWait.LIMIT).toNanos();",
     "return end;"
    ]
   ]
  },
  {
   "id": "763.9-leaves-an-unknown-node",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest",
   "expect": [
    "NodeSearchTest.aNodeThatIsNotKnownCannotBeLeft"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     " && node != null",
     ""
    ]
   ]
  },
  {
   "id": "763.10-first-proxy-pod-is-taken-away",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest",
   "expect": [
    "NodeSearchTest.onlyAProxyPodThatMayNotGoEverywhereIsTakenAway"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "return full.isEmpty() ? FullNodeWait.never() : FullNodeWait.of(",
     "return FullNodeWait.of("
    ]
   ]
  },
  {
   "id": "763.38-proxy-pod-leaves-no-time",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest",
   "expect": [
    "NodeSearchTest.onlyAProxyPodThatMayNotGoEverywhereIsTakenAway"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "FullNodeWait.of(shortened(NO_OTHER_NODE), lastMoment(end))",
     "FullNodeWait.of(shortened(NO_OTHER_NODE), end)"
    ]
   ]
  },
  {
   "id": "763.35-asking-settles-the-end",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.StartTimeTest",
   "expect": [
    "StartTimeTest.askingForTheProvisionalEndLeavesTheProxiesTheirOwnTime"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/StartTime.java",
     "        return end == null ? System.nanoTime() + agentLimit.toNanos() : end;\n",
     "        if (end == null) {\n            end = System.nanoTime() + agentLimit.toNanos();\n        }\n        return end;\n"
    ]
   ]
  },
  {
   "id": "763.36-time-begins-twice",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.StartTimeTest",
   "expect": [
    "StartTimeTest.theTimeBeginsOnce"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/StartTime.java",
     "if (end == null) {",
     "if (true) {"
    ]
   ]
  },
  {
   "id": "763.39-removal-has-the-whole-time",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.StartTimeTest",
   "expect": [
    "StartTimeTest.aRemovalEndsAfterAMinuteOrWithTheCreate"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairRemoval.java",
     "return Math.min(end, now + GONE_WAIT.toNanos());",
     "return end;"
    ]
   ]
  }
 ],
 "late-claim": [
  {
   "id": "763.31-no-second-look-at-the-disk",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveRefusedLateTest",
   "expect": [
    "MoveRefusedLateTest.aDiskThatIsPlacedDuringTheRemovalKeepsTheProxies"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairRemoval.java",
     "        if (isItsDiskPlaced(removal)) {\n            return Removed.THE_UNIT_POD;\n        }\n",
     ""
    ]
   ]
  },
  {
   "id": "763.32-no-look-before-the-new-unit-pod",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveRefusedLateTest",
   "expect": [
    "MoveRefusedLateTest.aCancelDuringThatRemovalMakesNoNewUnitPod"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "            failIfCancelled(runId);\n            createUnitPod(attempt.unit(), proxies);\n            failIfCancelled(runId);\n",
     "            createUnitPod(attempt.unit(), proxies);\n            failIfCancelled(runId);\n"
    ]
   ]
  },
  {
   "id": "763.33-no-look-after-the-new-unit-pod",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveRefusedLateTest",
   "expect": [
    "MoveRefusedLateTest.aCancelJustBeforeThatUnitPodEndsTheStartAtOnce"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "            failIfCancelled(runId);\n            createUnitPod(attempt.unit(), proxies);\n            failIfCancelled(runId);\n",
     "            failIfCancelled(runId);\n            createUnitPod(attempt.unit(), proxies);\n"
    ]
   ]
  },
  {
   "id": "763.34-time-begins-before-the-removal",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveRefusedLateTest",
   "expect": [
    "MoveRefusedLateTest.aWebPodThatIsNotMovedKeepsItsOwnTime"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "        PairRemoval.Removed removed = removal.removed(",
     "        attempt.time().begin(end);\n        PairRemoval.Removed removed = removal.removed("
    ]
   ]
  },
  {
   "id": "763.27-stays-on-the-last-node",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest --tests *.MoveToAnotherNodeTest",
   "expect": [
    "NodeSearchTest.afterTheLastMoveThePairGoesBackToAnyNodeAndStays",
    "MoveToAnotherNodeTest.afterTheLastMoveTheUnitCanStartOnTheFirstNode"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "mayMove = !ended && node != null;",
     "mayMove = !ended && node != null && full.size() < MAX_MOVES;"
    ]
   ]
  },
  {
   "id": "763.28-moves-while-the-disk-is-made",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveWithAClaimTest",
   "expect": [
    "MoveWithAClaimTest.aUnitWhoseDiskIsBeingMadeIsNotMoved"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairRemoval.java",
     " || isItsDiskPlaced(removal)) {",
     ") {"
    ]
   ]
  },
  {
   "id": "763.30-every-pod-waits-for-the-disk",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveWithAClaimTest",
   "expect": [
    "MoveWithAClaimTest.aProxyPodThatNoOtherNodeTakesGoesBackWhateverTheClaimSays"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairRemoval.java",
     "UnitNames.unitPod(runId).equals(removal.full().pod()) && within(",
     "within("
    ]
   ]
  }
 ],
 "stop": [
  {
   "id": "763.16-no-look-before-the-new-pods",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveStoppedTest",
   "expect": [
    "MoveStoppedTest.aCancelDuringTheRemovalMakesNoNewPod"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "        failIfCancelled(attempt.runId());\n        createProxySide(attempt);\n",
     "        createProxySide(attempt);\n"
    ]
   ]
  },
  {
   "id": "763.17-no-look-after-the-new-pods",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveStoppedTest",
   "expect": [
    "MoveStoppedTest.aCancelJustBeforeTheNewProxyPodRemovesItAgain"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "        createProxySide(attempt);\n        failIfCancelled(attempt.runId());\n",
     "        createProxySide(attempt);\n"
    ]
   ]
  },
  {
   "id": "763.23-does-not-wait-until-gone",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveStoppedTest",
   "expect": [
    "MoveStoppedTest.anOldProxyPodThatDoesNotGoStopsTheMove"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairRemoval.java",
     "        for (String pod : pods) {\n            awaitGone(pod, removal);\n        }\n",
     ""
    ]
   ]
  },
  {
   "id": "763.24-waits-with-no-end",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveStoppedTest",
   "expect": [
    "MoveStoppedTest.anOldProxyPodThatDoesNotGoStopsTheMove"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairRemoval.java",
     "if (System.nanoTime() > removal.deadline()) {",
     "if (false) {"
    ]
   ]
  },
  {
   "id": "763.40-scheduler-words-are-lost",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveStoppedTest",
   "expect": [
    "MoveStoppedTest.anOldProxyPodThatDoesNotGoStopsTheMove"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairRemoval.java",
     " to a node with room. The scheduler said\"\n                    + \" about \" + removal.full().pod() + \": \" + removal.full().getMessage());",
     " to a node with room\");"
    ]
   ]
  },
  {
   "id": "763.43-failed-create-leaves-the-pods",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveStoppedTest",
   "expect": [
    "MoveStoppedTest.aProxyPodThatIsThereAlreadyFailsTheUnitAndIsRemoved"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/UnitTeardown.java",
     "deleteEvery(runId, Set.of(), faults::add);",
     "deleteSecrets(runId);"
    ],
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/UnitTeardown.java",
     "                destroy(runId);\n",
     "                client.configMaps().inNamespace(namespace).withName(UnitNames.anchor(runId)).delete();\n"
    ]
   ]
  }
 ],
 "move-1": [
  {
   "id": "763.15-time-starts-again",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveToAnotherNodeTest",
   "expect": [
    "MoveToAnotherNodeTest.aUnitThatFindsNoRoomAnywhereFailsInTheTimeOfOneStart"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/StartTime.java",
     "return end == null ? System.nanoTime() + agentLimit.toNanos() : end;",
     "return System.nanoTime() + agentLimit.toNanos();"
    ],
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/StartTime.java",
     "        begin(provisionalEnd());\n        return end;\n",
     "        return provisionalEnd();\n"
    ]
   ]
  },
  {
   "id": "763.18-web-pod-stays-away",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveToAnotherNodeTest",
   "expect": [
    "MoveToAnotherNodeTest.theWebPodMovesWithItsUnit"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "if (unit.spec().web() != null) {",
     "if (unit.spec().web() != null && attempt.search().full().isEmpty()) {"
    ]
   ]
  },
  {
   "id": "763.19-waits-for-the-web-pod",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveToAnotherNodeTest",
   "expect": [
    "MoveToAnotherNodeTest.aNodeWithNoRoomForTheWebPodIsLeftToo"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "time.forProxies(search.roomBesideIt(time.provisionalEnd()))",
     "time.forProxies(FullNodeWait.never())"
    ]
   ]
  }
 ],
 "move-2": [
  {
   "id": "763.44-last-pair-does-not-wait",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveToAnotherNodeTest",
   "expect": [
    "MoveToAnotherNodeTest.aUnitThatFindsNoRoomAnywhereFailsInTheTimeOfOneStart"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "private boolean ended;",
     "boolean ended;"
    ],
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     ": FullNodeWait.never();\n    }\n\n    /**\n     * A pair",
     ": ended ? FullNodeWait.of(Duration.ZERO, end) : FullNodeWait.never();\n    }\n\n    /**\n     * A pair"
    ],
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "                if (isUnitPodAloneRemoved(attempt, full)) {",
     "                if (attempt.search().ended) {\n                    throw UnitNotStartedException.runtime(\"no node with room was found for the pod \" + full.pod()\n                            + \": not scheduled: Unschedulable \" + full.getMessage());\n                }\n                if (isUnitPodAloneRemoved(attempt, full)) {"
    ]
   ]
  },
  {
   "id": "763.45-time-does-not-begin",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveToAnotherNodeTest",
   "expect": [
    "MoveToAnotherNodeTest.theProxiesAfterAFirstWebMoveHaveTheTimeOfTheAgent"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "            attempt.time().begin(end);\n",
     ""
    ]
   ]
  },
  {
   "id": "763.46-late-web-pod-stays",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveToAnotherNodeTest",
   "expect": [
    "MoveToAnotherNodeTest.aWebPodThatIsRefusedLateInTheFirstWaitStillMoves"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "search.roomBesideIt(time.provisionalEnd())",
     "search.roomBesideIt(time.proxiesEnd())"
    ]
   ]
  }
 ]
};

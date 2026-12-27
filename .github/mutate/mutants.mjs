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
     "since >= limit.toNanos() ?",
     "since >= limit.toNanos() / 2 ?"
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
   "id": "763.3-pod-with-a-node",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.FullNodeWaitTest",
   "expect": [
    "FullNodeWaitTest.aPodWithANodeIsNotWithoutOne"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/FullNodeWait.java",
     "pod.getSpec().getNodeName() != null || ",
     ""
    ]
   ]
  },
  {
   "id": "763.4-pod-with-a-container",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.FullNodeWaitTest",
   "expect": [
    "FullNodeWaitTest.aPodWithAContainerIsNotWithoutANode"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/FullNodeWait.java",
     " || !UnitStartFailure.statuses(pod).isEmpty()\n",
     "\n"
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
     "unplaced(pod).filter(message -> message.contains(\"Insufficient \")\n                || message.contains(\"Too many pods\")).isPresent()",
     "unplaced(pod).isPresent()"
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
     "return mayMove && isTimeLeft ?",
     "return mayMove ?"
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
   "id": "763.14-one-requirement-for-all-nodes",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodePlacementTest",
   "expect": [
    "NodePlacementTest.aProxyPodThatStaysAwayFromFullNodesKeepsEverythingElse"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodePlacement.java",
     "others = fullNodes.stream().map(node -> new NodeSelectorRequirementBuilder()\n                .withKey(NODE_NAME_FIELD).withOperator(NOT_IN).withValues(node).build()).toList();",
     "others = List.of(new NodeSelectorRequirementBuilder()\n                .withKey(NODE_NAME_FIELD).withOperator(NOT_IN).withValues(fullNodes).build());"
    ]
   ]
  }
 ],
 "move-1": [
  {
   "id": "763.7-three-moves",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest --tests *.MoveToAnotherNodeTest",
   "expect": [
    "NodeSearchTest.afterTheLastMoveThePairGoesBackToAnyNodeAndStays",
    "MoveToAnotherNodeTest.afterTheLastMoveTheUnitCanStartOnTheFirstNode"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "MAX_MOVES = 2;",
     "MAX_MOVES = 3;"
    ]
   ]
  },
  {
   "id": "763.26-goes-on-after-the-last-move",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest --tests *.MoveToAnotherNodeTest",
   "expect": [
    "NodeSearchTest.afterTheLastMoveThePairGoesBackToAnyNodeAndStays",
    "MoveToAnotherNodeTest.afterTheLastMoveTheUnitCanStartOnTheFirstNode"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "if (node == null || full.size() == MAX_MOVES) {",
     "if (node == null) {"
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
  }
 ],
 "move-2": [
  {
   "id": "763.6-full-node-is-not-named",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveToAnotherNodeTest",
   "expect": [
    "MoveToAnotherNodeTest.aUnitThatFindsNoRoomAnywhereFailsInTheTimeOfOneStart"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/UnitStart.java",
     "UnitStartFailure.detail(FullNodeWait.named(headline, pod), pod, tail)",
     "UnitStartFailure.detail(headline, pod, tail)"
    ]
   ]
  },
  {
   "id": "763.11-search-does-not-end",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveToAnotherNodeTest",
   "expect": [
    "MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "            ended = true;\n",
     ""
    ]
   ]
  },
  {
   "id": "763.12-full-nodes-stay-out",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveToAnotherNodeTest",
   "expect": [
    "MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "            full.clear();\n",
     ""
    ]
   ]
  },
  {
   "id": "763.15-time-starts-again",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveToAnotherNodeTest",
   "expect": [
    "MoveToAnotherNodeTest.aUnitThatFindsNoRoomAnywhereFailsInTheTimeOfOneStart"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/StartTime.java",
     "if (end == null) {",
     "if (true) {"
    ]
   ]
  }
 ],
 "move-3": [
  {
   "id": "763.13-goes-to-the-full-node-again",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveToAnotherNodeTest",
   "expect": [
    "MoveToAnotherNodeTest.aUnitWhoseNodeIsFullStartsOnAnotherNode"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodePlacement.java",
     "if (fullNodes.isEmpty()) {",
     "if (true) {"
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
     "if (unit.spec().web() != null && fullNodes.isEmpty()) {"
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
     "time.forProxies(search.roomBesideIt(time.proxiesEnd()))",
     "time.forProxies(FullNodeWait.never())"
    ]
   ]
  },
  {
   "id": "763.20-proxy-pod-without-the-claim",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveToAnotherNodeTest",
   "expect": [
    "MoveToAnotherNodeTest.aUnitThatStartsFromACheckpointKeepsItsClaimInTheNewProxyPod"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "return CheckpointClaim.of(unit.spec())\n                .map(from -> CheckpointClaim.onTheProxyPod(proxy, handoff.reader(from.run(), CheckpointClaim.VOLUME)))\n                .orElse(proxy);",
     "return proxy;"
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
     "        failIfCancelled(unit.runId());\n        createProxySide(unit, search.full());\n",
     "        createProxySide(unit, search.full());\n"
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
     "        createProxySide(unit, search.full());\n        failIfCancelled(unit.runId());\n",
     "        createProxySide(unit, search.full());\n"
    ]
   ]
  },
  {
   "id": "763.21-delete-by-name-alone",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveStoppedTest",
   "expect": [
    "MoveStoppedTest.aUnitPodThatGetsItsNodeAtTheLastMomentIsNotMoved"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairRemoval.java",
     "\n                    .lockResourceVersion(pod.getMetadata().getResourceVersion()).delete();",
     ".delete();"
    ]
   ]
  },
  {
   "id": "763.22-conflict-counts-as-deleted",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveStoppedTest",
   "expect": [
    "MoveStoppedTest.aUnitPodThatGetsItsNodeAtTheLastMomentIsNotMoved"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairRemoval.java",
     "HttpURLConnection.HTTP_CONFLICT) {\n                return false;",
     "HttpURLConnection.HTTP_CONFLICT) {\n                return true;"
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
     "        for (String pod : pods) {\n            awaitGone(pod, deadline);\n        }\n",
     ""
    ]
   ]
  }
 ],
 "stop-claim": [
  {
   "id": "763.24-waits-with-no-end",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveStoppedTest",
   "expect": [
    "MoveStoppedTest.anOldProxyPodThatDoesNotGoStopsTheMove"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairRemoval.java",
     "if (System.nanoTime() > deadline) {",
     "if (false) {"
    ]
   ]
  },
  {
   "id": "763.25-cleanup-on-an-interrupted-thread",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveStoppedTest",
   "expect": [
    "MoveStoppedTest.aWorkerThatStopsDuringTheMoveLeavesNothing"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/UnitCreate.java",
     "boolean interrupted = Thread.interrupted();",
     "boolean interrupted = Thread.currentThread().isInterrupted();"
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
     " || isItsDiskPlaced(runId, name, deadline)) {",
     ") {"
    ]
   ]
  },
  {
   "id": "763.29-bound-volume-counts-as-a-node",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveWithAClaimTest",
   "expect": [
    "MoveWithAClaimTest.aUnitWhoseDiskWasBoundWithoutANodeMoves"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/DiskHandoff.java",
     "return claimsOf(runId).stream().map(claim -> claim.getMetadata().getAnnotations())\n                .anyMatch(",
     "return claimsOf(runId).stream().anyMatch(claim -> claim.getSpec().getVolumeName() != null)\n                || claimsOf(runId).stream().map(claim -> claim.getMetadata().getAnnotations())\n                .anyMatch("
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
     "return UnitNames.unitPod(runId).equals(name) && within(",
     "return within("
    ]
   ]
  }
 ]
};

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
     "since >= limit.toNanos();",
     "since >= limit.toNanos() / 2;"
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
     "            since = null;\n            return Optional.empty();",
     "            return Optional.empty();"
    ]
   ]
  },
  {
   "id": "763.60-ripe-refusal-stays-ripe",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.FullNodeWaitTest",
   "expect": [
    "FullNodeWaitTest.afterARipeRefusalTheTimeBeginsAgain"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/FullNodeWait.java",
     "        since = null;\n        return refused;",
     "        return refused;"
    ]
   ]
  },
  {
   "id": "763.37-moves-after-the-last-moment",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.FullNodeWaitTest --tests *.NodeSearchTest",
   "expect": [
    "FullNodeWaitTest.aRefusalThatIsRipeTooLateMovesNothing",
    "NodeSearchTest.aUnitDoesNotLeaveOutANodeWhenThereIsNoTimeToGoBack"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/FullNodeWait.java",
     "if (!isRipe || lastMoment.getAsLong() - nowNanos < 0) {",
     "if (!isRipe) {"
    ]
   ]
  },
  {
   "id": "763.8-no-reserve",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest",
   "expect": [
    "NodeSearchTest.theWayBackNeedsOnlyTheTimeOfAStart"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "() -> end.getAsLong() - reserve.toNanos()",
     "end"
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
     "return node == null || isAtItsLastNode ?",
     "return isAtItsLastNode ?"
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
     "return full.isEmpty() || nodeOfTheDisk != null ? FullNodeWait.never()\n                : room(",
     "return room("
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
     "room(shortened(NO_OTHER_NODE), end, shortened(FullNodeWait.LIMIT))",
     "room(shortened(NO_OTHER_NODE), end, Duration.ZERO)"
    ]
   ]
  },
  {
   "id": "763.51-move-has-the-time-of-a-start",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest",
   "expect": [
    "NodeSearchTest.aUnitDoesNotLeaveOutANodeWhenThereIsNoTimeToGoBack",
    "NodeSearchTest.aShortStartTimeoutShortensBothTimes"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "return mayLeaveOutANode ? start.plus(shortened(NO_OTHER_NODE)) : start;",
     "return start;"
    ]
   ]
  },
  {
   "id": "763.52-way-back-needs-both-times",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest",
   "expect": [
    "NodeSearchTest.theWayBackNeedsOnlyTheTimeOfAStart"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "return mayLeaveOutANode ? start.plus(shortened(NO_OTHER_NODE)) : start;",
     "return start.plus(shortened(NO_OTHER_NODE));"
    ]
   ]
  },
  {
   "id": "763.55-proxy-pod-leaves-the-disk",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest",
   "expect": [
    "NodeSearchTest.aProxyPodThatMustBeWhereTheDiskIsWaitsThere"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "full.isEmpty() || nodeOfTheDisk != null ?",
     "full.isEmpty() ?"
    ]
   ]
  },
  {
   "id": "763.56-no-last-node",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest",
   "expect": [
    "NodeSearchTest.afterTheLastMoveThePairStaysAtTheNodeOfTheDisk",
    "NodeSearchTest.aPairThatWentBackMayStillFollowItsDiskOnce"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "return node == null || isAtItsLastNode ?",
     "return node == null ?"
    ]
   ]
  },
  {
   "id": "763.58-move-to-the-disk-is-not-counted",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest",
   "expect": [
    "NodeSearchTest.afterTheLastMoveThePairStaysAtTheNodeOfTheDisk"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "        if (diskNode != null) {\n            moves++;\n",
     "        if (diskNode != null) {\n"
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
     "fullNodes.stream().map(node -> nodeName(NOT_IN, node)).toList()",
     "List.of(new NodeSelectorRequirementBuilder()\n                .withKey(NODE_NAME_FIELD).withOperator(NOT_IN).withValues(fullNodes).build())"
    ]
   ]
  },
  {
   "id": "763.61-stays-away-from-the-disk",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodePlacementTest",
   "expect": [
    "NodePlacementTest.aProxyPodThatFollowsADiskKeepsEverythingElse"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodePlacement.java",
     "nodeName(IN, node)",
     "nodeName(NOT_IN, node)"
    ]
   ]
  }
 ],
 "move-1": [
  {
   "id": "763.7-three-moves",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest --tests *.MoveToAnotherNodeTest.afterTheLastMoveTheUnitCanStartOnTheFirstNode --tests *.MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere",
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
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest --tests *.MoveToAnotherNodeTest.afterTheLastMoveTheUnitCanStartOnTheFirstNode --tests *.MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere",
   "expect": [
    "NodeSearchTest.afterTheLastMoveThePairGoesBackToAnyNodeAndStays",
    "MoveToAnotherNodeTest.afterTheLastMoveTheUnitCanStartOnTheFirstNode"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "if (!hadANode || moves >= MAX_MOVES) {",
     "if (!hadANode) {"
    ]
   ]
  },
  {
   "id": "763.27-stays-on-the-last-node",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest --tests *.MoveToAnotherNodeTest.afterTheLastMoveTheUnitCanStartOnTheFirstNode --tests *.MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere",
   "expect": [
    "NodeSearchTest.theWayBackNeedsOnlyTheTimeOfAStart",
    "MoveToAnotherNodeTest.afterTheLastMoveTheUnitCanStartOnTheFirstNode"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "return node == null || isAtItsLastNode ?",
     "return node == null || isAtItsLastNode || moves == MAX_MOVES ?"
    ]
   ]
  },
  {
   "id": "763.11-search-does-not-end",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest --tests *.MoveToAnotherNodeTest.afterTheLastMoveTheUnitCanStartOnTheFirstNode --tests *.MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere",
   "expect": [
    "MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere",
    "NodeSearchTest.afterTheLastMoveThePairGoesBackToAnyNodeAndStays"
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
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest --tests *.MoveToAnotherNodeTest.afterTheLastMoveTheUnitCanStartOnTheFirstNode --tests *.MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere",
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
  }
 ],
 "move-2": [
  {
   "id": "763.13-goes-to-the-full-node-again",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveToAnotherNodeTest.aUnitWhoseNodeIsFullStartsOnAnotherNode --tests *.MoveToAnotherNodeTest.theWebPodMovesWithItsUnit --tests *.MoveToAnotherNodeTest.aNodeWithNoRoomForTheWebPodIsLeftToo --tests *.MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere --tests *.MoveToAnotherNodeTest.aWebPodThatIsRefusedLateInTheFirstWaitStillMoves",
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
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveToAnotherNodeTest.aUnitWhoseNodeIsFullStartsOnAnotherNode --tests *.MoveToAnotherNodeTest.theWebPodMovesWithItsUnit --tests *.MoveToAnotherNodeTest.aNodeWithNoRoomForTheWebPodIsLeftToo --tests *.MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere --tests *.MoveToAnotherNodeTest.aWebPodThatIsRefusedLateInTheFirstWaitStillMoves",
   "expect": [
    "MoveToAnotherNodeTest.theWebPodMovesWithItsUnit"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "private int moves;",
     "int moves;"
    ],
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "if (unit.spec().web() != null) {",
     "if (unit.spec().web() != null && search.moves == 0) {"
    ]
   ]
  },
  {
   "id": "763.19-waits-for-the-web-pod",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveToAnotherNodeTest.aUnitWhoseNodeIsFullStartsOnAnotherNode --tests *.MoveToAnotherNodeTest.theWebPodMovesWithItsUnit --tests *.MoveToAnotherNodeTest.aNodeWithNoRoomForTheWebPodIsLeftToo --tests *.MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere --tests *.MoveToAnotherNodeTest.aWebPodThatIsRefusedLateInTheFirstWaitStillMoves",
   "expect": [
    "MoveToAnotherNodeTest.aNodeWithNoRoomForTheWebPodIsLeftToo"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "web = roomBesideIt(end);",
     "web = FullNodeWait.never();"
    ]
   ]
  },
  {
   "id": "763.44-last-pair-does-not-wait",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveToAnotherNodeTest.aUnitWhoseNodeIsFullStartsOnAnotherNode --tests *.MoveToAnotherNodeTest.theWebPodMovesWithItsUnit --tests *.MoveToAnotherNodeTest.aNodeWithNoRoomForTheWebPodIsLeftToo --tests *.MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere --tests *.MoveToAnotherNodeTest.aWebPodThatIsRefusedLateInTheFirstWaitStillMoves",
   "expect": [
    "MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairRemoval.java",
     "return diskNode == null ? !search.mayLeaveAFullNode() : search.isAt(diskNode);",
     "return diskNode != null && search.isAt(diskNode);"
    ]
   ]
  },
  {
   "id": "763.46-late-web-pod-stays",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveToAnotherNodeTest.aUnitWhoseNodeIsFullStartsOnAnotherNode --tests *.MoveToAnotherNodeTest.theWebPodMovesWithItsUnit --tests *.MoveToAnotherNodeTest.aNodeWithNoRoomForTheWebPodIsLeftToo --tests *.MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere --tests *.MoveToAnotherNodeTest.aWebPodThatIsRefusedLateInTheFirstWaitStillMoves",
   "expect": [
    "MoveToAnotherNodeTest.aWebPodThatIsRefusedLateInTheFirstWaitStillMoves"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "search.roomForTheWebPod(time::provisionalEnd)",
     "search.roomForTheWebPod(time::proxiesEnd)"
    ],
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "attempt.time()::provisionalEnd",
     "attempt.time()::proxiesEnd"
    ]
   ]
  }
 ],
 "disk": [
  {
   "id": "763.30-disk-node-is-lost",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest --tests *.MoveToTheDiskTest",
   "expect": [
    "MoveToTheDiskTest.aProxyPodThatNoOtherNodeTakesGoesToTheDisk",
    "MoveToTheDiskTest.aPairOnAnotherNodeThanItsDiskGoesToTheDisk"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairRemoval.java",
     "new Removed(Part.ALL_PODS, diskNode)",
     "new Removed(Part.ALL_PODS, null)"
    ]
   ]
  },
  {
   "id": "763.53-any-disk-keeps-the-unit",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest --tests *.MoveToTheDiskTest",
   "expect": [
    "MoveToTheDiskTest.aPairOnAnotherNodeThanItsDiskGoesToTheDisk"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairRemoval.java",
     "return diskNode == null ? !search.mayLeaveAFullNode() : search.isAt(diskNode);",
     "return diskNode != null || !search.mayLeaveAFullNode();"
    ]
   ]
  },
  {
   "id": "763.54-does-not-follow-the-disk",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest --tests *.MoveToTheDiskTest",
   "expect": [
    "MoveToTheDiskTest.aPairOnAnotherNodeThanItsDiskGoesToTheDisk",
    "NodeSearchTest.aProxyPodThatMustBeWhereTheDiskIsWaitsThere"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "return nodeOfTheDisk == null ? NodePlacement.awayFrom(proxy, full) : NodePlacement.onlyOn(proxy, nodeOfTheDisk);",
     "return NodePlacement.awayFrom(proxy, full);"
    ]
   ]
  },
  {
   "id": "763.57-ended-search-never-moves",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest --tests *.MoveToTheDiskTest",
   "expect": [
    "MoveToTheDiskTest.aPairThatWentBackToAWrongNodeGoesToTheDiskToo",
    "NodeSearchTest.aPairThatWentBackMayStillFollowItsDiskOnce"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "isAtItsLastNode = ended && nodeOfTheDisk != null;",
     "isAtItsLastNode = ended;"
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
     "return diskNode == null ? !search.mayLeaveAFullNode() : search.isAt(diskNode);",
     "return diskNode == null && !search.mayLeaveAFullNode();"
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
     "        return claimsOf(runId).stream().map(claim -> claim.getMetadata().getAnnotations())\n",
     "        if (claimsOf(runId).stream().anyMatch(claim -> claim.getSpec().getVolumeName() != null)) {\n            return Optional.of(\"test-node-a\");\n        }\n        return claimsOf(runId).stream().map(claim -> claim.getMetadata().getAnnotations())\n"
    ]
   ]
  }
 ],
 "slow": [
  {
   "id": "763.47-web-pod-is-not-watched",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveWithASlowProxyTest",
   "expect": [
    "MoveWithASlowProxyTest.aWebPodWithoutRoomMovesTheUnitBeforeItsProxiesHaveStarted"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "if (attempt.unit().spec().web() == null || node == null) {",
     "if (true) {"
    ]
   ]
  },
  {
   "id": "763.48-new-wait-each-time",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveWithASlowProxyTest",
   "expect": [
    "MoveWithASlowProxyTest.aWebPodWithoutRoomMovesTheUnitBeforeItsProxiesHaveStarted"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "if (web == null) {",
     "if (true) {"
    ]
   ]
  },
  {
   "id": "763.49-web-time-begins-again",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveWithASlowProxyTest",
   "expect": [
    "MoveWithASlowProxyTest.theTimeOfARefusedWebPodGoesOnWhenTheProxiesHaveStarted"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "search.roomForTheWebPod(time::provisionalEnd)",
     "search.roomBesideIt(time::provisionalEnd)"
    ]
   ]
  },
  {
   "id": "763.50-no-second-pause",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveWithASlowProxyTest",
   "expect": [
    "MoveWithASlowProxyTest.twoPodsAreNotReadMoreOftenThanOne"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "        UnitStart.pause(web.getMetadata().getName());\n",
     ""
    ]
   ]
  },
  {
   "id": "763.59-time-begins-before-the-create",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveWithASlowProxyTest",
   "expect": [
    "MoveWithASlowProxyTest.theTimeOfTheFirstProxiesBeginsWhenTheirPodIsThere"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "        createProxySide(unit, search);\n        Attempt attempt = new Attempt(unit, search, new StartTime(config));\n",
     "        Attempt attempt = new Attempt(unit, search, new StartTime(config));\n        createProxySide(unit, search);\n"
    ]
   ]
  },
  {
   "id": "763.62-proxy-pod-without-a-node",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveWithASlowProxyTest",
   "expect": [
    "MoveWithASlowProxyTest.aWebPodWithoutRoomMovesTheUnitBeforeItsProxiesHaveStarted"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "if (attempt.unit().spec().web() == null || node == null) {",
     "if (attempt.unit().spec().web() == null) {"
    ]
   ]
  }
 ],
 "stop-late": [
  {
   "id": "763.16-no-look-before-the-new-pods",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveStoppedTest",
   "expect": [
    "MoveStoppedTest.aCancelDuringTheRemovalMakesNoNewPod"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "        failIfCancelled(attempt.runId());\n        createProxySide(attempt.unit(), attempt.search());\n        failIfCancelled(attempt.runId());\n",
     "        createProxySide(attempt.unit(), attempt.search());\n        failIfCancelled(attempt.runId());\n"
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
     "        failIfCancelled(attempt.runId());\n        createProxySide(attempt.unit(), attempt.search());\n        failIfCancelled(attempt.runId());\n",
     "        failIfCancelled(attempt.runId());\n        createProxySide(attempt.unit(), attempt.search());\n"
    ]
   ]
  },
  {
   "id": "763.31-no-second-look-at-the-disk",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveRefusedLateTest",
   "expect": [
    "MoveRefusedLateTest.aDiskThatIsPlacedDuringTheRemovalKeepsTheProxies"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairRemoval.java",
     "        if (removal.isForTheUnitPod() && diskNode != null && request.search().isAt(diskNode)) {\n            return new Removed(Part.THE_UNIT_POD, diskNode);\n        }\n",
     ""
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
     "        PairRemoval.Removed removed =\n",
     "        attempt.time().begin(end);\n        PairRemoval.Removed removed =\n"
    ]
   ]
  }
 ]
};

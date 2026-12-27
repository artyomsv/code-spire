export const G={
 "quick": [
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
   "id": "763.8-no-reserve",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest",
   "expect": [
    "NodeSearchTest.aUnitThatUsedItsMovesNeedsOnlyTheTimeOfAStart"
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
    "NodeSearchTest.aProxyPodThatNoNodeTakesMayGoBackLate"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "room(shortened(NO_OTHER_NODE), end, shortened(NO_OTHER_NODE))",
     "room(shortened(NO_OTHER_NODE), end, Duration.ZERO)"
    ]
   ]
  },
  {
   "id": "763.63-way-back-needs-a-whole-start",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest",
   "expect": [
    "NodeSearchTest.aProxyPodThatNoNodeTakesMayGoBackLate"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "room(shortened(NO_OTHER_NODE), end, shortened(NO_OTHER_NODE))",
     "room(shortened(NO_OTHER_NODE), end, shortened(FullNodeWait.LIMIT))"
    ]
   ]
  },
  {
   "id": "763.65-leaves-a-node-after-the-way-back",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest",
   "expect": [
    "NodeSearchTest.aPairThatIsMadeAgainAfterTheWayBackMayStillGoToAnyNode"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "if (ended || !hadANode || moves >= MAX_MOVES) {",
     "if (!hadANode || moves >= MAX_MOVES) {"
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
    "NodeSearchTest.aUnitThatUsedItsMovesNeedsOnlyTheTimeOfAStart"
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
 "move": [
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
     "if (ended || !hadANode || moves >= MAX_MOVES) {",
     "if (ended || !hadANode) {"
    ]
   ]
  },
  {
   "id": "763.27-stays-on-the-last-node",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest --tests *.MoveToAnotherNodeTest.afterTheLastMoveTheUnitCanStartOnTheFirstNode --tests *.MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere",
   "expect": [
    "NodeSearchTest.aUnitThatUsedItsMovesNeedsOnlyTheTimeOfAStart",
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
  },
  {
   "id": "763.44-last-pair-does-not-wait",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeSearchTest --tests *.MoveToAnotherNodeTest.afterTheLastMoveTheUnitCanStartOnTheFirstNode --tests *.MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere",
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
  }
 ],
 "disk": [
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
  }
 ],
 "slow-1": [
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
 "slow-2": [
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
     "        createProxySide(unit, search);\n        Attempt attempt = new Attempt(unit, search, new StartTime(config),\n                new ImagePullWait(config.unitStartTimeout()));\n",
     "        Attempt attempt = new Attempt(unit, search, new StartTime(config),\n                new ImagePullWait(config.unitStartTimeout()));\n        createProxySide(unit, search);\n"
    ]
   ]
  },
  {
   "id": "763.64-image-time-begins-again",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveWithASlowProxyTest",
   "expect": [
    "MoveWithASlowProxyTest.aMissingProxyImageFailsInItsTimeAlsoWhenTheWebPodHasNoRoom"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     ".with(attempt.proxyImages())",
     ""
    ]
   ]
  }
 ]
};

export const G={
 "rule": [
  {
   "id": "763.7-three-moves",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest",
   "expect": [
    "NodeRuleTest.whatComesAfterARefusal",
    "NodeRuleTest.everySearchEndsAfterEightNewPairs"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     "MAX_MOVES = 2;",
     "MAX_MOVES = 3;"
    ]
   ]
  },
  {
   "id": "763.8-no-reserve",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest",
   "expect": [
    "NodeSearchTest.nothingMovesInTheLastMinute",
    "NodeSearchTest.aProxyPodThatNoNodeTakesMayGoBackLate"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "() -> end.getAsLong() - limit.toNanos()",
     "end"
    ]
   ]
  },
  {
   "id": "763.9-leaves-an-unknown-node",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest",
   "expect": [
    "NodeRuleTest.whatComesAfterARefusal"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     "refusal.node() != null && moves",
     "moves"
    ]
   ]
  },
  {
   "id": "763.10-first-proxy-pod-is-taken-away",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest",
   "expect": [
    "NodeSearchTest.onlyAProxyPodThatMayNotGoEverywhereIsTakenAway"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "rule.isFree() ? FullNodeWait.never() : room(",
     "room("
    ]
   ]
  },
  {
   "id": "763.11-free-pair-is-not-counted",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest",
   "expect": [
    "NodeRuleTest.aFreePairThatIsMadeAgainWithoutARuleCountsToo",
    "NodeRuleTest.everySearchEndsAfterEightNewPairs"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     "new NodeRule(MAX_MOVES, follows + 1, List.of(), null)",
     "new NodeRule(moves, follows, List.of(), null)"
    ]
   ]
  },
  {
   "id": "763.12-full-nodes-stay-out",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest",
   "expect": [
    "NodeRuleTest.theWayBackLeavesOutNoNodeAndKeepsTheMovesThatAreLeft",
    "NodeRuleTest.everySearchEndsAfterEightNewPairs"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     "new NodeRule(moves, follows, List.of(), null)",
     "new NodeRule(moves, follows, full, null)"
    ]
   ]
  },
  {
   "id": "763.37-moves-after-the-last-moment",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.FullNodeWaitTest --tests *.NodeSearchTest",
   "expect": [
    "FullNodeWaitTest.aRefusalThatIsRipeTooLateMovesNothing",
    "NodeSearchTest.nothingMovesInTheLastMinute"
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
   "id": "763.38-twice-the-reserve",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest",
   "expect": [
    "NodeSearchTest.nothingMovesInTheLastMinute",
    "NodeSearchTest.aProxyPodThatNoNodeTakesMayGoBackLate"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "end.getAsLong() - limit.toNanos()",
     "end.getAsLong() - 2 * limit.toNanos()"
    ]
   ]
  },
  {
   "id": "763.51-search-has-the-time-of-a-start",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest",
   "expect": [
    "NodeSearchTest.aUnitDoesNotLeaveOutANodeWhenThereIsNoTimeToGoBack"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "shortened(NO_OTHER_NODE).plus(shortened(FullNodeWait.LIMIT))",
     "shortened(FullNodeWait.LIMIT)"
    ]
   ]
  },
  {
   "id": "763.52-search-time-is-not-shortened",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest",
   "expect": [
    "NodeSearchTest.aShortStartTimeoutShortensEveryTime"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "shortened(NO_OTHER_NODE).plus(shortened(FullNodeWait.LIMIT))",
     "NO_OTHER_NODE.plus(FullNodeWait.LIMIT)"
    ]
   ]
  },
  {
   "id": "763.55-bound-pair-is-free",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest",
   "expect": [
    "NodeSearchTest.aPairAtTheNodeOfTheDiskIsStillWatched"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     "return only == null && full.isEmpty();",
     "return full.isEmpty();"
    ]
   ]
  },
  {
   "id": "763.56-follows-the-disk-for-ever",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest",
   "expect": [
    "NodeRuleTest.whatComesAfterARefusal",
    "NodeRuleTest.everySearchEndsAfterEightNewPairs"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     "return follows < MAX_MOVES ? Way.THE_NODE_OF_THE_DISK : Way.ANY_NODE;",
     "return Way.THE_NODE_OF_THE_DISK;"
    ]
   ]
  },
  {
   "id": "763.58-follow-is-not-counted",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest",
   "expect": [
    "NodeRuleTest.everySearchEndsAfterEightNewPairs"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     "new NodeRule(moves, follows + 1, full, refusal.diskNode())",
     "new NodeRule(moves, follows, full, refusal.diskNode())"
    ]
   ]
  },
  {
   "id": "763.63-proxy-pod-waits-a-minute",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest",
   "expect": [
    "NodeSearchTest.onlyAProxyPodThatMayNotGoEverywhereIsTakenAway"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "room(shortened(NO_OTHER_NODE), end)",
     "room(shortened(FullNodeWait.LIMIT), end)"
    ]
   ]
  },
  {
   "id": "763.67-searches-with-no-time",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest",
   "expect": [
    "NodeRuleTest.whatComesAfterARefusal",
    "NodeRuleTest.everySearchEndsAfterEightNewPairs",
    "NodeSearchTest.aPairThatIsMadeLateGoesToAnyNodeAtOnce"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     " && refusal.hasTimeToSearch()",
     ""
    ]
   ]
  },
  {
   "id": "763.74-free-pair-does-not-count-a-follow",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest",
   "expect": [
    "NodeRuleTest.aFreePairThatIsMadeAgainWithoutARuleCountsToo",
    "NodeRuleTest.everySearchEndsAfterEightNewPairs"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     "new NodeRule(MAX_MOVES, follows + 1, List.of(), null)",
     "new NodeRule(MAX_MOVES, follows, List.of(), null)"
    ]
   ]
  }
 ],
 "away": [
  {
   "id": "763.26-goes-on-after-the-last-move",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere --tests *.MoveToAnotherNodeTest.afterTheLastMoveTheUnitCanStartOnTheFirstNode --tests *.MoveToAnotherNodeTest.aUnitWhoseNodeIsFullStartsOnAnotherNode --tests *.MoveToAnotherNodeTest.theProxiesAfterAFirstWebMoveHaveTheTimeOfTheAgent",
   "expect": [
    "NodeRuleTest.whatComesAfterARefusal",
    "MoveToAnotherNodeTest.afterTheLastMoveTheUnitCanStartOnTheFirstNode"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     " && moves < MAX_MOVES",
     ""
    ]
   ]
  },
  {
   "id": "763.27-stays-on-the-last-node",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere --tests *.MoveToAnotherNodeTest.afterTheLastMoveTheUnitCanStartOnTheFirstNode --tests *.MoveToAnotherNodeTest.aUnitWhoseNodeIsFullStartsOnAnotherNode --tests *.MoveToAnotherNodeTest.theProxiesAfterAFirstWebMoveHaveTheTimeOfTheAgent",
   "expect": [
    "NodeRuleTest.whatComesAfterARefusal",
    "MoveToAnotherNodeTest.afterTheLastMoveTheUnitCanStartOnTheFirstNode"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     "return isWithItsDisk || (isFree() && way(refusal) == Way.ANY_NODE);",
     "return isWithItsDisk || moves == MAX_MOVES || (isFree() && way(refusal) == Way.ANY_NODE);"
    ]
   ]
  },
  {
   "id": "763.44-last-pair-does-not-wait",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere --tests *.MoveToAnotherNodeTest.afterTheLastMoveTheUnitCanStartOnTheFirstNode --tests *.MoveToAnotherNodeTest.aUnitWhoseNodeIsFullStartsOnAnotherNode --tests *.MoveToAnotherNodeTest.theProxiesAfterAFirstWebMoveHaveTheTimeOfTheAgent",
   "expect": [
    "NodeRuleTest.whatComesAfterARefusal",
    "NodeRuleTest.everySearchEndsAfterEightNewPairs",
    "MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     "return isWithItsDisk || (isFree() && way(refusal) == Way.ANY_NODE);",
     "return isWithItsDisk;"
    ]
   ]
  },
  {
   "id": "763.45-time-does-not-begin",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere --tests *.MoveToAnotherNodeTest.afterTheLastMoveTheUnitCanStartOnTheFirstNode --tests *.MoveToAnotherNodeTest.aUnitWhoseNodeIsFullStartsOnAnotherNode --tests *.MoveToAnotherNodeTest.theProxiesAfterAFirstWebMoveHaveTheTimeOfTheAgent",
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
   "id": "763.65-free-pair-always-stays",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere --tests *.MoveToAnotherNodeTest.afterTheLastMoveTheUnitCanStartOnTheFirstNode --tests *.MoveToAnotherNodeTest.aUnitWhoseNodeIsFullStartsOnAnotherNode --tests *.MoveToAnotherNodeTest.theProxiesAfterAFirstWebMoveHaveTheTimeOfTheAgent",
   "expect": [
    "NodeRuleTest.whatComesAfterARefusal",
    "MoveToAnotherNodeTest.aUnitWhoseNodeIsFullStartsOnAnotherNode"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     "return isWithItsDisk || (isFree() && way(refusal) == Way.ANY_NODE);",
     "return isWithItsDisk || isFree();"
    ]
   ]
  },
  {
   "id": "763.73-way-back-ends-the-search",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere --tests *.MoveToAnotherNodeTest.afterTheLastMoveTheUnitCanStartOnTheFirstNode --tests *.MoveToAnotherNodeTest.aUnitWhoseNodeIsFullStartsOnAnotherNode --tests *.MoveToAnotherNodeTest.theProxiesAfterAFirstWebMoveHaveTheTimeOfTheAgent",
   "expect": [
    "NodeRuleTest.theWayBackLeavesOutNoNodeAndKeepsTheMovesThatAreLeft",
    "NodeRuleTest.everySearchEndsAfterEightNewPairs",
    "MoveToAnotherNodeTest.withNoOtherNodeThePairGoesBackAndWaitsThere"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     "new NodeRule(moves, follows, List.of(), null)",
     "new NodeRule(MAX_MOVES, follows, List.of(), null)"
    ]
   ]
  }
 ],
 "disk-1": [
  {
   "id": "763.30-disk-node-is-lost",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest --tests *.MoveToTheDiskTest",
   "expect": [
    "MoveToTheDiskTest.aProxyPodThatNoOtherNodeTakesGoesToTheDisk",
    "MoveToTheDiskTest.aPairOnAnotherNodeThanItsDiskGoesToTheDisk"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairRemoval.java",
     "        removeEveryPod(removal);\n        return new Removed(Part.ALL_PODS, diskNode(removal));\n",
     "        removeEveryPod(removal);\n        return new Removed(Part.ALL_PODS, null);\n"
    ]
   ]
  },
  {
   "id": "763.53-any-disk-keeps-the-unit",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest --tests *.MoveToTheDiskTest",
   "expect": [
    "NodeRuleTest.whatComesAfterARefusal",
    "MoveToTheDiskTest.aPairOnAnotherNodeThanItsDiskGoesToTheDisk"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     "isWithItsDisk = refusal.diskNode() != null && refusal.diskNode().equals(place);",
     "isWithItsDisk = refusal.diskNode() != null;"
    ]
   ]
  },
  {
   "id": "763.54-does-not-follow-the-disk",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest --tests *.MoveToTheDiskTest",
   "expect": [
    "NodeSearchTest.aPairAtTheNodeOfTheDiskIsStillWatched",
    "MoveToTheDiskTest.aPairOnAnotherNodeThanItsDiskGoesToTheDisk"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     "return only == null ? NodePlacement.awayFrom(proxy, full) : NodePlacement.onlyOn(proxy, only);",
     "return NodePlacement.awayFrom(proxy, full);"
    ]
   ]
  },
  {
   "id": "763.57-no-follow-after-the-last-move",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest --tests *.MoveToTheDiskTest",
   "expect": [
    "NodeRuleTest.whatComesAfterARefusal",
    "MoveToTheDiskTest.aPairThatWentBackToAWrongNodeGoesToTheDiskToo"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     "return follows < MAX_MOVES ?",
     "return follows < MAX_MOVES && moves < MAX_MOVES ?"
    ]
   ]
  }
 ],
 "disk-2": [
  {
   "id": "763.68-bound-proxy-pod-waits-for-ever",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest --tests *.MoveToTheDiskTest",
   "expect": [
    "NodeSearchTest.aPairAtTheNodeOfTheDiskIsStillWatched",
    "MoveToTheDiskTest.aProxyPodWhoseDiskLosesItsNodeGoesToAnyNode"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "return rule.isFree() ?",
     "return rule.isFree() || rule.only() != null ?"
    ]
   ]
  },
  {
   "id": "763.69-bound-unit-pod-waits-for-ever",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest --tests *.MoveToTheDiskTest",
   "expect": [
    "NodeSearchTest.aPairAtTheNodeOfTheDiskIsStillWatched",
    "MoveToTheDiskTest.aUnitPodWhoseDiskLosesItsNodeLeavesThatNode"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeSearch.java",
     "        return room(shortened(FullNodeWait.LIMIT), end);",
     "        return rule.only() != null ? FullNodeWait.never() : room(shortened(FullNodeWait.LIMIT), end);"
    ]
   ]
  },
  {
   "id": "763.70-bound-pair-always-stays",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest --tests *.MoveToTheDiskTest",
   "expect": [
    "NodeRuleTest.whatComesAfterARefusal",
    "NodeRuleTest.everySearchEndsAfterEightNewPairs",
    "MoveToTheDiskTest.aProxyPodWhoseDiskLosesItsNodeGoesToAnyNode",
    "MoveToTheDiskTest.aUnitPodWhoseDiskLosesItsNodeLeavesThatNode"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     "return isWithItsDisk || (isFree() && way(refusal) == Way.ANY_NODE);",
     "return isWithItsDisk || only != null || (isFree() && way(refusal) == Way.ANY_NODE);"
    ]
   ]
  },
  {
   "id": "763.71-wrong-node-counts-as-full",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest --tests *.MoveToTheDiskTest",
   "expect": [
    "NodeRuleTest.aNodeThatWasLeftForTheDiskIsNotAFullOne",
    "MoveToTheDiskTest.aUnitPodWhoseDiskLosesItsNodeLeavesThatNode"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     "new NodeRule(moves, follows + 1, full, refusal.diskNode())",
     "new NodeRule(moves, follows + 1, refusal.node() == null ? full\n                    : Stream.concat(full.stream(), Stream.of(refusal.node())).distinct().toList(), refusal.diskNode())"
    ]
   ]
  },
  {
   "id": "763.72-place-without-the-rule",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.NodeSearchTest --tests *.MoveToTheDiskTest",
   "expect": [
    "NodeRuleTest.whatComesAfterARefusal",
    "MoveToTheDiskTest.aProxyPodWhoseDiskLosesItsNodeGoesToAnyNode"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     "String place = refusal.node() == null ? only : refusal.node();",
     "String place = refusal.node();"
    ]
   ]
  }
 ],
 "late": [
  {
   "id": "763.28-moves-while-the-disk-is-made",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.NodeRuleTest --tests *.MoveWithAClaimTest",
   "expect": [
    "NodeRuleTest.whatComesAfterARefusal",
    "MoveWithAClaimTest.aUnitWhoseDiskIsBeingMadeIsNotMoved"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/NodeRule.java",
     "isWithItsDisk = refusal.diskNode() != null && refusal.diskNode().equals(place);",
     "isWithItsDisk = false;"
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
     "            if (removal.staysHere(diskNode)) {\n                return new Removed(Part.THE_UNIT_POD, diskNode);\n            }\n",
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
 ],
 "stop": [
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
  }
 ],
 "slow": [
  {
   "id": "763.62-proxy-pod-without-a-node",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveWithASlowProxyTest.theTimeOfTheWebPodBeginsWhenTheProxyPodHasItsNode",
   "expect": [
    "MoveWithASlowProxyTest.theTimeOfTheWebPodBeginsWhenTheProxyPodHasItsNode"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "if (attempt.unit().spec().web() == null || node == null) {",
     "if (attempt.unit().spec().web() == null) {"
    ]
   ]
  },
  {
   "id": "763.64-image-time-begins-again",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveWithASlowProxyTest.aMissingProxyImageFailsInItsTimeAlsoWhenTheWebPodHasNoRoom",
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
  },
  {
   "id": "763.66-time-from-before-the-removal",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveWithASlowRemovalTest",
   "expect": [
    "MoveWithASlowRemovalTest.aRemovalThatUsesUpTheTimeLeadsStraightToAnyNode"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "leave(Attempt attempt, NodeFullException full, String diskNode) {",
     "leave(Attempt attempt, NodeFullException full, String diskNode, long took) {"
    ],
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "leave(diskNode, attempt.time().end())",
     "leave(diskNode, attempt.time().end() + took)"
    ],
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "        long end = attempt.time().provisionalEnd();\n",
     "        long before = System.nanoTime();\n        long end = attempt.time().provisionalEnd();\n"
    ],
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "leave(attempt, full, removed.diskNode());",
     "leave(attempt, full, removed.diskNode(), System.nanoTime() - before);"
    ]
   ]
  },
  {
   "id": "763.75-disk-node-from-before-the-removal",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveWithASlowRemovalTest",
   "expect": [
    "MoveWithASlowRemovalTest.aDiskThatLosesItsNodeDuringTheRemovalDoesNotBindTheNewPair"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairRemoval.java",
     "        removeEveryPod(removal);\n        return new Removed(Part.ALL_PODS, diskNode(removal));\n",
     "        String seen = diskNode(removal);\n        removeEveryPod(removal);\n        return new Removed(Part.ALL_PODS, seen);\n"
    ]
   ]
  }
 ]
};

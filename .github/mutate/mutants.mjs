export const G={
 "r73": [
  {
   "id": "2.73-old-row-of-heartbeats",
   "tests": ":spire-run-worker:test --tests *.HeartbeatLivenessTest",
   "expect": [
    "HeartbeatLivenessTest.aHeartbeatThatComesDuringTheQuestionIsSeenWholeOrNotAtAll"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeartbeatLiveness.java",
     "        Instant now = clock.instant();\n        Beats seen = beats.get();\n        return isSteady(seen, now) && !seen.steadySince().plus(time)",
     "        Instant since = beats.get().steadySince();\n        Instant now = clock.instant();\n        Beats seen = beats.get();\n        return isSteady(seen, now) && !since.plus(time)"
    ]
   ]
  }
 ],
 "r74": [
  {
   "id": "2.74-removal-locks-every-host",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest --tests *.TwoHostsGuestGuardsTest",
   "expect": [
    "TwoHostsRemovalTest.anotherHostPublishesDuringTheRemovalOfAGuest",
    "TwoHostsRemovalTest.anotherHostChecksAndBuildsOnDuringTheRemovalOfAGuest",
    "TwoHostsRemovalTest.anotherHostTakesTheNextPermitWhileThePublisherOfTheLastOneIsRemoved",
    "TwoHostsRemovalTest.anotherHostPublishesWhileTheDiskIsRemoved",
    "TwoHostsRemovalTest.anotherHostPublishesDuringAStop",
    "TwoHostsGuestGuardsTest.theDaemonIsAskedOnceBeforeTheLock"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "        if (hasOwnRemovals(host)) {\n            lockAlone(removal, host, heldRunId);\n        } else {\n            lock(removal, heldRunId);\n        }\n",
     "        lock(removal, heldRunId);\n"
    ]
   ]
  }
 ],
 "r75": [
  {
   "id": "2.75-removal-locks-one-host-always",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest",
   "expect": [
    "TwoHostsRemovalTest.aHostThatKeepsItsUnitsLocksTheBuildItself"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "        if (hasOwnRemovals(host)) {\n            lockAlone(removal, host, heldRunId);\n        } else {\n            lock(removal, heldRunId);\n        }\n",
     "        lockAlone(removal, host, heldRunId);\n"
    ]
   ]
  }
 ],
 "r76": [
  {
   "id": "2.76-permit-takes-no-host-lock",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest",
   "expect": [
    "TwoHostsRemovalTest.aUserOnTheSameHostWaitsForTheRemoval"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkPublicationClaims.java",
     "            HeldBuildRows.lockHere(c, host, request.runId());\n",
     ""
    ]
   ]
  }
 ],
 "r77": [
  {
   "id": "2.77-use-takes-no-host-lock",
   "tests": ":spire-run-worker:test --tests *.TwoHostsGuestGuardsTest",
   "expect": [
    "TwoHostsGuestGuardsTest.theDaemonIsAskedOnceBeforeTheLock"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "        lockHere(claim, host, heldRunId);\n",
     ""
    ]
   ]
  }
 ],
 "r78": [
  {
   "id": "2.78-guest-removal-locks-all",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest",
   "expect": [
    "TwoHostsRemovalTest.anotherHostPublishesDuringTheRemovalOfAGuest"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestRows.java",
     "HeldBuildRows.lockForRemoval(c, host, guest.runId())",
     "HeldBuildRows.lock(c, guest.runId())"
    ]
   ]
  }
 ],
 "r79": [
  {
   "id": "2.79-give-back-locks-all",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest",
   "expect": [
    "TwoHostsRemovalTest.anotherHostTakesTheNextPermitWhileThePublisherOfTheLastOneIsRemoved"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/DeclinedPermits.java",
     "HeldBuildRows.lockForRemoval(c, host, runId);",
     "HeldBuildRows.lock(c, runId);"
    ]
   ]
  }
 ],
 "r80": [
  {
   "id": "2.80-disk-removal-locks-all",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest",
   "expect": [
    "TwoHostsRemovalTest.anotherHostPublishesWhileTheDiskIsRemoved"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldDisks.java",
     "HeldBuildRows.lockForRemoval(c, host, runId);",
     "HeldBuildRows.lock(c, runId);"
    ]
   ]
  }
 ]
};

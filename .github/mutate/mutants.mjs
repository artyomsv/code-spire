export const G={
 "locks-1": [
  {
   "id": "2.74-removal-locks-every-host",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest --tests *.TwoHostsGuestGuardsTest --tests *.TwoNamesOnOneDaemonTest",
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
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildLocks.java",
     "return hasOwnRemovals(host) ? aloneOnHost(host, heldRunId) : List.of(c -> HeldBuildRows.lock(c, heldRunId));",
     "return List.of(c -> HeldBuildRows.lock(c, heldRunId));"
    ]
   ]
  },
  {
   "id": "2.75-removal-locks-one-host-always",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest --tests *.TwoHostsGuestGuardsTest --tests *.TwoNamesOnOneDaemonTest",
   "expect": [
    "TwoHostsRemovalTest.aHostThatKeepsItsUnitsLocksTheBuildItself"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildLocks.java",
     "return hasOwnRemovals(host) ? aloneOnHost(host, heldRunId) : List.of(c -> HeldBuildRows.lock(c, heldRunId));",
     "return aloneOnHost(host, heldRunId);"
    ]
   ]
  },
  {
   "id": "2.76-permit-takes-no-host-lock",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest --tests *.TwoHostsGuestGuardsTest --tests *.TwoNamesOnOneDaemonTest",
   "expect": [
    "TwoHostsRemovalTest.aUserOnTheSameHostWaitsForTheRemoval"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkPublicationClaims.java",
     "HeldBuildLocks.takeWithin(c, HeldBuildLocks.forUse(host, request.runId()), wait);",
     "HeldBuildLocks.takeWithin(c, java.util.List.of(x -> HeldBuildRows.lock(x, request.runId())), wait);"
    ]
   ]
  },
  {
   "id": "2.77-use-takes-no-host-lock",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest --tests *.TwoHostsGuestGuardsTest --tests *.TwoNamesOnOneDaemonTest",
   "expect": [
    "TwoHostsGuestGuardsTest.theDaemonIsAskedOnceBeforeTheLock"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "HeldBuildLocks.take(claim, HeldBuildLocks.forUse(host, heldRunId));",
     "lock(claim, heldRunId);"
    ]
   ]
  }
 ],
 "locks-2": [
  {
   "id": "2.78-guest-removal-locks-all",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest --tests *.TwoHostsGuestGuardsTest --tests *.TwoNamesOnOneDaemonTest",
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
  },
  {
   "id": "2.79-give-back-locks-all",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest --tests *.TwoHostsGuestGuardsTest --tests *.TwoNamesOnOneDaemonTest",
   "expect": [
    "TwoHostsRemovalTest.anotherHostTakesTheNextPermitWhileThePublisherOfTheLastOneIsRemoved"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/DeclinedPermits.java",
     "HeldBuildLocks.takeWithin(c, HeldBuildLocks.forRemoval(host, runId), WaitLimit.of(clearWait));",
     "HeldBuildLocks.takeWithin(c, List.of(x -> HeldBuildRows.lock(x, runId)), WaitLimit.of(clearWait));"
    ]
   ]
  },
  {
   "id": "2.80-disk-removal-locks-all",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest --tests *.TwoHostsGuestGuardsTest --tests *.TwoNamesOnOneDaemonTest",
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
  },
  {
   "id": "2.81-stop-locks-all",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest --tests *.TwoHostsGuestGuardsTest --tests *.TwoNamesOnOneDaemonTest",
   "expect": [
    "TwoHostsRemovalTest.anotherHostPublishesDuringAStop"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldStops.java",
     "HeldBuildRows.lockForRemoval(c, host, heldRunId)",
     "HeldBuildRows.lock(c, heldRunId)"
    ]
   ]
  }
 ],
 "names": [
  {
   "id": "2.102-daemon-is-not-locked",
   "tests": ":spire-run-worker:test --tests *.TwoNamesOnOneDaemonTest --tests *.RunHostTest",
   "expect": [
    "TwoNamesOnOneDaemonTest.aPublicationWaitsForTheRemovalOfAGuestUnderTheOtherName",
    "TwoNamesOnOneDaemonTest.aPublicationWaitsForTheDiskThatGoesUnderTheOtherName",
    "TwoNamesOnOneDaemonTest.aPublicationWaitsForAStopUnderTheOtherName"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildLocks.java",
     "if (host.daemon() == null) {",
     "if (true) {"
    ]
   ]
  },
  {
   "id": "2.103-name-is-not-locked",
   "tests": ":spire-run-worker:test --tests *.TwoNamesOnOneDaemonTest --tests *.RunHostTest",
   "expect": [
    "TwoNamesOnOneDaemonTest.aWorkerThatDoesNotKnowItsDaemonWaitsForOneOfItsNameThatDoes"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildLocks.java",
     "return List.of(name, c -> take(",
     "return List.of(c -> take("
    ]
   ]
  },
  {
   "id": "2.104-daemon-is-forgotten",
   "tests": ":spire-run-worker:test --tests *.TwoNamesOnOneDaemonTest --tests *.RunHostTest",
   "expect": [
    "RunHostTest.theSettingReplacesTheMeasuredName",
    "TwoNamesOnOneDaemonTest.aPublicationWaitsForTheRemovalOfAGuestUnderTheOtherName",
    "TwoNamesOnOneDaemonTest.aPublicationWaitsForTheDiskThatGoesUnderTheOtherName",
    "TwoNamesOnOneDaemonTest.aPublicationWaitsForAStopUnderTheOtherName"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/RunHost.java",
     "daemon = measured.orElse(null);",
     "daemon = null;"
    ]
   ]
  },
  {
   "id": "2.109-each-lock-has-its-own-time",
   "tests": ":spire-run-worker:test --tests *.TwoNamesOnOneDaemonTest --tests *.RunHostTest",
   "expect": [
    "TwoNamesOnOneDaemonTest.theTimeOfAPermitCoversTheLocksOfTheNameAndOfTheDaemon"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildLocks.java",
     "        for (BuildTransaction.Lock lock : locks) {\n            HeldBuildRows.limitLockWaits(c, wait.left());\n            lock.take(c);\n",
     "        HeldBuildRows.limitLockWaits(c, wait.left());\n        for (BuildTransaction.Lock lock : locks) {\n            lock.take(c);\n"
    ]
   ]
  }
 ]
};

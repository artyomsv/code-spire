export const G={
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
 "worker": [
  {
   "id": "3.37-renaming-without-factory_run",
   "tests": ":spire-run-worker:test --tests *.RenamedHostTest --tests *.HeldElsewherePermitTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     ",\n                        \"UPDATE orchestrator.factory_run SET held_host='%1$s' WHERE held_host='%2$s';\"",
     ""
    ]
   ],
   "expect": [
    "RenamedHostTest.theStatementsRunWhenABuildHasAGuestRowUnderBothNames"
   ]
  },
  {
   "id": "4.43-known-without-a-place-said",
   "tests": ":spire-run-worker:test --tests *.RenamedHostTest --tests *.HeldElsewherePermitTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     " && isSaidBefore(runId)",
     ""
    ]
   ],
   "expect": [
    "HeldElsewherePermitTest.aDrainedWorkerLeavesThePermitsOfSuchABuildToItsHostToo"
   ]
  }
 ],
 "orchestrator": [
  {
   "id": "5.6-clock-from-the-age",
   "tests": ":spire-orchestrator:test --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT",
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
   "tests": ":spire-orchestrator:test --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT",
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
  },
  {
   "id": "5.8-given-back-is-not-counted",
   "tests": ":spire-orchestrator:test --tests *.WorkHostWaitIT --tests *.WorkGivenBackAgainIT",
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
  }
 ]
};

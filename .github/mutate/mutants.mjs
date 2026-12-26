export const G={
 "one": [
  {
   "id": "4.6-stopping-worker-answers",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "        if (registry.isStopping()) {\n            return false; // Each kind of work leaves its command to the next worker. A question to the store takes time that a stop has not.\n        }\n",
     ""
    ]
   ],
   "expect": [
    "HeldElsewhereTest.aStoppingWorkerAsksAndAnswersNothing"
   ]
  },
  {
   "id": "4.42-own-host-is-elsewhere",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     " && !row.host().equals(host.id())",
     ""
    ]
   ],
   "expect": [
    "HeldElsewherePermitTest.theDrainedHostOfTheBuildStillGivesItsPermitBack"
   ]
  },
  {
   "id": "4.18-permit-is-claimed",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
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
   "id": "4.41-drained-worker-declines",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitHandBack.java",
     " || worker.elsewhere.isKnownElsewhere(request.runId())",
     ""
    ]
   ],
   "expect": [
    "aDrainedWorkerLeavesThePermitsOfSuchABuildToItsHostToo"
   ]
  },
  {
   "id": "2.27-settles-by-the-arm-alone",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "\"((COALESCE(published_on=?,held_by=?) AND (\"",
     "\"((held_by=? AND (\""
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "host.id(), host.arm(), stale, asking.leases.ownerId(), host.id(), host.armOfDropped(), stale, stale}",
     "host.arm(), stale, asking.leases.ownerId(), host.id(), host.armOfDropped(), stale, stale}"
    ]
   ],
   "expect": [
    "aHostDoesNotEndThePublicationOfAnotherHost",
    "aHostThatKeepsItsUnitsEndsNoPublicationOfAnotherHost"
   ]
  }
 ]
};

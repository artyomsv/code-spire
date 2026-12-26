export const G={
 "fresh": [
  {
   "id": "2.59-host-of-the-disk-is-ignored",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest",
   "expect": [
    "OtherHostsPublicationTest.aPublicationFromTheDiskThatNamesNoHostIsLeftToTheHostOfTheBuild",
    "OtherHostsPublicationTest.aStoredBuildThatIsPublishedFromTheDiskAndNamesNoHostIsLeftToItsHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "(published_on IS NOT NULL OR ",
     "(true OR published_on IS NOT NULL OR "
    ]
   ]
  },
  {
   "id": "2.60-long-silence-ends-nothing",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest",
   "expect": [
    "OtherHostsPublicationTest.aLongSilenceEndsAPublicationThatNamesNoHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "PUBLISHER_MAY_BE_HERE + \" OR \" + LONG_SILENT",
     "PUBLISHER_MAY_BE_HERE + \" OR false AND \" + LONG_SILENT"
    ]
   ]
  },
  {
   "id": "2.61-own-host-has-it-not",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest",
   "expect": [
    "OtherHostsPublicationTest.aPublicationFromTheDiskThatNamesNoHostIsLeftToTheHostOfTheBuild",
    "OtherHostsPublicationTest.aStoredBuildThatIsPublishedFromTheDiskAndNamesNoHostIsLeftToItsHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "PUBLISHER_MAY_BE_HERE = \"(\" + HeldHosts.IS_HERE",
     "PUBLISHER_MAY_BE_HERE = \"((\" + HeldHosts.IS_HERE + \" AND false)\""
    ]
   ]
  },
  {
   "id": "2.62-no-host-is-nobodys",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest",
   "expect": [
    "OtherHostsPublicationTest.aBuildWithoutAHostIsSettledByItsArm"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "\" OR held_on IS NULL OR (stored_at",
     "\" OR (stored_at"
    ]
   ]
  },
  {
   "id": "2.63-store-is-left-to-the-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest",
   "expect": [
    "OtherHostsPublicationTest.aPublicationFromAStoreIsSettledByAnyHostWhenItNamesNone"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "(stored_at IS NOT NULL AND",
     "(false AND stored_at IS NOT NULL AND"
    ]
   ]
  },
  {
   "id": "2.64-place-is-ignored",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest",
   "expect": [
    "OtherHostsPublicationTest.aStoredBuildThatIsPublishedFromTheDiskAndNamesNoHostIsLeftToItsHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     " AND publish_from IS DISTINCT FROM 'DISK'",
     ""
    ]
   ]
  },
  {
   "id": "2.27-settles-by-the-arm-alone",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "COALESCE(published_on=?,held_by=?)",
     "held_by=?"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "host.id(), host.arm(), stale, host.id(), stale, stale, asking",
     "host.arm(), stale, host.id(), stale, stale, asking"
    ]
   ],
   "expect": [
    "TwoHostsGiveBackTest.aPublicationOfAnOlderWorkerIsNotEndedByAnotherHost",
    "aHostThatKeepsItsUnitsEndsNoPublicationOfAnotherHost"
   ]
  },
  {
   "id": "2.27+28-both",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "COALESCE(published_on=?,held_by=?)",
     "held_by=?"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "host.id(), host.arm(), stale, host.id(), stale, stale, asking",
     "host.arm(), stale, host.id(), stale, stale, asking"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedWork.java",
     "            LostPublication lost = new LostPublication(worker);\n            if (lost.isOf(held)) {\n                if (worker.liveness.isSteadyFor(Duration.ofSeconds(worker.staleAfterSeconds))) {\n                    lost.end(held, horizon);\n                }\n                return; // Before any look for a unit: this host has none, and finding none says nothing.\n            }\n",
     ""
    ]
   ],
   "expect": [
    "aHostDoesNotEndThePublicationOfAnotherHost",
    "aHostThatKeepsItsUnitsEndsNoPublicationOfAnotherHost"
   ]
  },
  {
   "id": "2.29-no-other-host-in-the-list",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "\n                OR (published_on<>? AND held_by=? AND\n            \"\"\" + LONG_SILENT + \"))\\n\";",
     "\n                )\n            \"\"\";"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "asking.leases.ownerId(),\n                host.id(), host.armOfDropped(), stale, stale};",
     "asking.leases.ownerId()};"
    ]
   ],
   "expect": [
    "aPublicationOfALostHost"
   ]
  },
  {
   "id": "2.30-every-arm-ends-a-lost-one",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "host.armOfDropped(), stale, stale}",
     "host.arm(), stale, stale}"
    ]
   ],
   "expect": [
    "aHostThatKeepsItsUnitsEndsNoPublicationOfAnotherHost"
   ]
  }
 ]
};

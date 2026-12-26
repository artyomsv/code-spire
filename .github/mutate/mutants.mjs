export const G={
 "fresh": [
  {
   "id": "764.r2.1-every-host-may-have-it",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest",
   "expect": [
    "OtherHostsPublicationTest.onlyTheHostOfTheDiskReadsItsPublisher",
    "OtherHostsPublicationTest.aPublicationFromTheDiskOfAStoredBuildIsLeftToItsHost",
    "OtherHostsPublicationTest.aShorterSilenceEndsNothing",
    "OtherHostsPublicationTest.aPermitThatWasGivenBackIsClearedOnTheHostOfTheDisk"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "PUBLISHER_MAY_BE_HERE = \"(\" + HeldHosts.IS_HERE",
     "PUBLISHER_MAY_BE_HERE = \"(true OR \" + HeldHosts.IS_HERE"
    ]
   ]
  },
  {
   "id": "764.r2.2-own-host-has-it-not",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest",
   "expect": [
    "OtherHostsPublicationTest.onlyTheHostOfTheDiskReadsItsPublisher"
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
   "id": "764.r2.3-no-host-is-nobodys",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest",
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
   "id": "764.r2.4-store-is-left-to-the-host",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest",
   "expect": [
    "OtherHostsPublicationTest.aPublicationFromAStoreIsSettledByAnyHost",
    "OtherHostsPublicationTest.aPermitOfAStoredBuildThatWasGivenBackIsClearedByAnyHost"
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
   "id": "764.r2.5-place-is-ignored",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest",
   "expect": [
    "OtherHostsPublicationTest.aPublicationFromTheDiskOfAStoredBuildIsLeftToItsHost"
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
   "id": "764.r2.6-long-silence-ends-nothing",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest",
   "expect": [
    "OtherHostsPublicationTest.aLongSilenceEndsThePublicationOfALostHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "\" OR \" + LONG_SILENT + \")))\\n\"",
     "\" OR (false AND \" + LONG_SILENT + \"))))\\n\""
    ]
   ]
  },
  {
   "id": "764.r2.7-own-lease-is-ignored",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest",
   "expect": [
    "OtherHostsPublicationTest.aPublicationThatAWorkerTookOverStaysItsOwn"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "l.owner_id=?)\n                OR (",
     "l.owner_id=? AND false)\n                OR ("
    ]
   ]
  },
  {
   "id": "764.r2.8-row-may-be-fresh",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest",
   "expect": [
    "OtherHostsPublicationTest.aShorterSilenceEndsNothing"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "(updated_at < %1$s",
     "((true OR updated_at < %1$s)"
    ]
   ]
  },
  {
   "id": "764.r2.9-lease-may-be-fresh",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest",
   "expect": [
    "OtherHostsPublicationTest.aShorterSilenceEndsNothing"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "AND NOT EXISTS (SELECT 1 FROM runworker.run_lease l WHERE l.run_id=work_run.run_id AND l.heartbeat_at >= %1$s)",
     "AND (true OR NOT EXISTS (SELECT 1 FROM runworker.run_lease l WHERE l.run_id=work_run.run_id AND l.heartbeat_at >= %1$s))"
    ]
   ]
  },
  {
   "id": "764.r2.10-one-value-too-few",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest",
   "expect": [
    "OtherHostsPublicationTest",
    "UnfinishedWorkTest",
    "HeldPublicationRowTest"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "stale, host.id(), stale, stale};",
     "stale, host.id(), stale};"
    ]
   ]
  },
  {
   "id": "764.r2.11-list-has-no-host-value",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest",
   "expect": [
    "OtherHostsPublicationTest.aPermitThatWasGivenBackIsClearedOnTheHostOfTheDisk",
    "HeldPassWithoutUnitTest"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/DeclinedPermits.java",
     "            ps.setString(2, host.id());\n",
     ""
    ]
   ]
  },
  {
   "id": "764.r2.12-list-takes-every-host",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest",
   "expect": [
    "OtherHostsPublicationTest.aPermitThatWasGivenBackIsClearedOnTheHostOfTheDisk"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/DeclinedPermits.java",
     "HeldBuildRows.PUBLISHER_MAY_BE_HERE + \" ORDER",
     "\"(true OR \" + HeldBuildRows.PUBLISHER_MAY_BE_HERE + \")\" + \" ORDER"
    ]
   ]
  },
  {
   "id": "764.r2.13-take-back-takes-every-host",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest",
   "expect": [
    "OtherHostsPublicationTest.aPermitThatWasGivenBackIsClearedOnTheHostOfTheDisk"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/DeclinedPermits.java",
     "HeldBuildRows.PUBLISHER_MAY_BE_HERE)) {",
     "\"(true OR \" + HeldBuildRows.PUBLISHER_MAY_BE_HERE + \")\")) {"
    ]
   ]
  },
  {
   "id": "1.12-abandoned-any-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "(held_by IS NULL OR \" + HeldHosts.IS_HERE + \" OR \"",
     "(held_by IS NULL OR (true OR \" + HeldHosts.IS_HERE + \") OR \""
    ]
   ],
   "expect": [
    "TwoHostsRowsTest.aBuildOfAnotherHostIsAbandonedAfterTwoHoursAndNotAtOnce"
   ]
  }
 ]
};

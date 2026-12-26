export const G={
 "fresh": [
  {
   "id": "764.r3.1-claim-does-not-ask-again",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "NamedMeanwhileTest.aRowThatGotItsHostAfterTheListIsClaimedOnlyThere",
    "NamedMeanwhileTest.aClaimDoesNotPassANameThatIsBeingWritten"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunStore.java",
     "UnfinishedRows.maySettle(c, this, runId, staleBefore) && ",
     ""
    ]
   ]
  },
  {
   "id": "764.r3.2-claim-does-not-lock-the-row",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "NamedMeanwhileTest.aClaimDoesNotPassANameThatIsBeingWritten"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "MAY_BE_SETTLED + \" FOR UPDATE\"",
     "MAY_BE_SETTLED"
    ]
   ]
  },
  {
   "id": "764.r3.3-every-host-calls-it-gone",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "NamedMeanwhileTest.aNameAfterTheClaimStopsTheEnd"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "MAY_BE_CALLED_GONE = \"(\" + PUB",
     "MAY_BE_CALLED_GONE = \"(true OR \" + PUB"
    ]
   ]
  },
  {
   "id": "764.r3.4-long-silence-calls-nothing-gone",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "OtherHostsPublicationTest.aLongSilenceEndsThePublicationOfALostHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "\" OR updated_at < \"",
     "\" OR false AND updated_at < \""
    ]
   ]
  },
  {
   "id": "764.r3.5-every-host-ends-an-unstarted-one",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "NamedMeanwhileTest.anUnstartedPublicationIsNotEndedByAHostThatIsNotItsOwn"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PublicationPlaces.java",
     "+ UnfinishedRows.IS_LEFT_TO_THIS_HOST)",
     "+ \"(true OR \" + UnfinishedRows.IS_LEFT_TO_THIS_HOST + \")\")"
    ]
   ]
  },
  {
   "id": "764.r3.6-every-host-forgets-the-permit",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "NamedMeanwhileTest.aPermitThatWasGivenBackIsNotForgottenByAHostThatIsNotItsOwn"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "state='ready' AND \" + PUBLISHER_MAY_BE_HERE)",
     "state='ready' AND (true OR \" + PUBLISHER_MAY_BE_HERE + \")\")"
    ]
   ]
  },
  {
   "id": "764.r3.7-stored-meanwhile-is-named",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "HeldHostsTest.doesNotNameABuildThatAStoreGotMeanwhile"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "(stored_at IS NOT NULL)=?",
     "(true OR (stored_at IS NOT NULL)=?)"
    ]
   ]
  },
  {
   "id": "764.r3.8-own-host-has-it-not",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "OtherHostsPublicationTest.onlyTheHostOfTheDiskReadsItsPublisher",
    "NamedMeanwhileTest.aRowThatGotItsHostAfterTheListIsClaimedOnlyThere"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "PUBLISHER_MAY_BE_HERE = \"(\" + HeldHosts.IS_HERE",
     "PUBLISHER_MAY_BE_HERE = \"((\" + HeldHosts.IS_HERE + \" AND false)\""
    ]
   ]
  }
 ],
 "old": [
  {
   "id": "764.r2.1-every-host-may-have-it",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "OtherHostsPublicationTest.onlyTheHostOfTheDiskReadsItsPublisher",
    "OtherHostsPublicationTest.aPublicationFromTheDiskOfAStoredBuildIsLeftToItsHost",
    "OtherHostsPublicationTest.aShorterSilenceEndsNothing",
    "OtherHostsPublicationTest.aPermitThatWasGivenBackIsClearedOnTheHostOfTheDisk"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "PUBLISHER_MAY_BE_HERE = \"(\" + HeldHosts.IS_HERE",
     "PUBLISHER_MAY_BE_HERE = \"(true OR \" + HeldHosts.IS_HERE"
    ]
   ]
  },
  {
   "id": "764.r2.3-no-host-is-nobodys",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "OtherHostsPublicationTest.aBuildWithoutAHostIsSettledByItsArm"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "\" OR held_on IS NULL OR (stored_at",
     "\" OR (stored_at"
    ]
   ]
  },
  {
   "id": "764.r2.4-store-is-left-to-the-host",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "OtherHostsPublicationTest.aPublicationFromAStoreIsSettledByAnyHost",
    "OtherHostsPublicationTest.aPermitOfAStoredBuildThatWasGivenBackIsClearedByAnyHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "(stored_at IS NOT NULL AND",
     "(false AND stored_at IS NOT NULL AND"
    ]
   ]
  },
  {
   "id": "764.r2.5-place-is-ignored",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "OtherHostsPublicationTest.aPublicationFromTheDiskOfAStoredBuildIsLeftToItsHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     " AND publish_from IS DISTINCT FROM 'DISK'",
     ""
    ]
   ]
  },
  {
   "id": "764.r2.6-long-silence-ends-nothing",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "OtherHostsPublicationTest.aLongSilenceEndsThePublicationOfALostHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "\" OR \" + HeldBuildRows.LONG_SILENT + \")\";",
     "\" OR (false AND \" + HeldBuildRows.LONG_SILENT + \"))\";"
    ]
   ]
  },
  {
   "id": "764.r2.7-own-lease-is-ignored",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "OtherHostsPublicationTest.aPublicationThatAWorkerTookOverStaysItsOwn"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "l.owner_id=?)\n                OR (",
     "l.owner_id=? AND false)\n                OR ("
    ]
   ]
  },
  {
   "id": "764.r2.8-row-may-be-fresh",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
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
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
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
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "OtherHostsPublicationTest",
    "UnfinishedWorkTest",
    "HeldPublicationRowTest"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "stale, host.id(), stale, stale};",
     "stale, host.id(), stale};"
    ]
   ]
  },
  {
   "id": "764.r2.11-list-has-no-host-value",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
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
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "OtherHostsPublicationTest.aPermitThatWasGivenBackIsClearedOnTheHostOfTheDisk"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/DeclinedPermits.java",
     "UnfinishedRows.PUBLISHER_MAY_BE_HERE + \" ORDER",
     "\"(true OR \" + UnfinishedRows.PUBLISHER_MAY_BE_HERE + \")\" + \" ORDER"
    ]
   ]
  },
  {
   "id": "764.r2.13-take-back-takes-every-host",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "OtherHostsPublicationTest.aPermitThatWasGivenBackIsClearedOnTheHostOfTheDisk"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/DeclinedPermits.java",
     "UnfinishedRows.PUBLISHER_MAY_BE_HERE)) {",
     "\"(true OR \" + UnfinishedRows.PUBLISHER_MAY_BE_HERE + \")\")) {"
    ]
   ]
  },
  {
   "id": "764.10-question-has-no-limit",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "HeldHostsSilentRuntimeTest.theStartGoesOnAndHoldsNoConnectionMeanwhile"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "question.ask(() -> listedHere(unnamed), listLimit)",
     "listedHere(unnamed)"
    ]
   ]
  },
  {
   "id": "764.11-connection-is-held-meanwhile",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "HeldHostsSilentRuntimeTest.theStartGoesOnAndHoldsNoConnectionMeanwhile"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "    private int nameListed() throws SQLException {\n",
     "    private int nameListed() throws SQLException {\n        try (Connection held = dataSource.getConnection()) {\n"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "            named += name(row);\n        }\n        return named;\n",
     "            named += name(row);\n        }\n        return named;\n        }\n"
    ]
   ]
  },
  {
   "id": "1.12-abandoned-any-host",
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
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

export const G={
 "fresh": [
  {
   "id": "764.19-removal-names-nothing",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "UnnamedBuildTest.aRetiredBuildGetsItsHostAndIsRecorded",
    "UnnamedBuildTest.aPublishedBuildGetsItsHostAndIsRecorded"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldRemovals.java",
     "        worker.store.nameBeforeRemoval(new UnnamedBuild(unit, publication));\n",
     ""
    ]
   ]
  },
  {
   "id": "764.20-name-after-the-removal",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "UnnamedBuildTest.aRemovalThatFailsHalfwayIsStillOwedHere"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldRemovals.java",
     "        worker.store.nameBeforeRemoval(new UnnamedBuild(unit, publication));\n        publication.destroyHeld(unit, new PublicationKey(publicationKey));\n",
     "        publication.destroyHeld(unit, new PublicationKey(publicationKey));\n        worker.store.nameBeforeRemoval(new UnnamedBuild(unit, publication));\n"
    ]
   ]
  },
  {
   "id": "764.21-publisher-alone-names-the-build",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "UnnamedBuildTest.aPublisherAloneNamesNoStoredBuild"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnnamedBuild.java",
     "return HeldHosts.isMadeHere(runtime, unit, isStored);",
     "return true;"
    ]
   ]
  },
  {
   "id": "764.22-dropped-disk-is-warned-about",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "KnownHostsTest.theStartSaysNothingAboutABuildWhoseDiskWasDropped"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/KnownHosts.java",
     "(handoff_dropped_at IS NULL OR held_by IS DISTINCT FROM ?)",
     "(true OR held_by IS DISTINCT FROM ?)"
    ]
   ]
  },
  {
   "id": "764.23-namespace-build-is-not-warned-about",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "KnownHostsTest.theStartSaysNothingAboutABuildWhoseDiskWasDropped"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/KnownHosts.java",
     "held_by IS DISTINCT FROM ?",
     "held_by<>?"
    ]
   ]
  },
  {
   "id": "764.24-dropped-build-without-a-host-stays",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "TwoHostsRowsTest.nobodyRecordsABuildWithoutAHostAsGone"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "MAY_BE_RECORDED_GONE = \"(\" + IS_HERE + \" OR (handoff_dropped_at IS NOT NULL AND held_by=?",
     "MAY_BE_RECORDED_GONE = \"(\" + IS_HERE + \" OR (handoff_dropped_at IS NOT NULL AND held_on IS NOT NULL AND held_by=?"
    ]
   ]
  }
 ],
 "old": [
  {
   "id": "764.1-row-without-a-host-is-here",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "TwoHostsRowsTest.nobodyRecordsABuildWithoutAHostAsGone",
    "TwoHostsRowsTest.aBuildWithoutAHostIsAbandonedAfterTwoHoursAndNotAtOnce"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "IS_HERE = \"held_on=?\"",
     "IS_HERE = \"(held_on=? OR held_on IS NULL)\""
    ]
   ]
  },
  {
   "id": "764.2-started-host-is-not-known",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "KnownHostsTest.aHostThatHasOnlyStartedIsKnownAndGetsItsBuildsLater"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/KnownHosts.java",
     "NOT EXISTS (SELECT 1 FROM runworker.run_host h WHERE h.arm=? AND h.host<>?)",
     "(true OR NOT EXISTS (SELECT 1 FROM runworker.run_host h WHERE h.arm=? AND h.host<>?))"
    ]
   ]
  },
  {
   "id": "764.4-host-of-every-arm-counts",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "KnownHostsTest.aHostOfAnotherArmThatHasStartedChangesNothing"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/KnownHosts.java",
     "WHERE h.arm=? AND h.host<>?",
     "WHERE (true OR h.arm=?) AND h.host<>?"
    ]
   ]
  },
  {
   "id": "764.8-warns-with-the-lane-off",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "KnownHostsTest.theStartSaysThatOldBuildsNeedAHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/KnownHosts.java",
     "if (!host.takesBuilds()) {",
     "if (false) {"
    ]
   ]
  },
  {
   "id": "764.9-released-builds-count",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "KnownHostsTest.theStartSaysThatOldBuildsNeedAHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/KnownHosts.java",
     " AND released_at IS NULL",
     ""
    ]
   ]
  },
  {
   "id": "764.11-connection-is-held-meanwhile",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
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
     "            named += name(row.runId());\n        }\n        return named;\n",
     "            named += name(row.runId());\n        }\n        return named;\n        }\n"
    ]
   ]
  },
  {
   "id": "1.13-own-host-is-not-here",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "IS_HERE = \"held_on=?\"",
     "IS_HERE = \"(held_on=? AND false)\""
    ]
   ],
   "expect": [
    "TwoHostsRowsTest.twoWorkersOfOneHostStillReplaceEachOther"
   ]
  },
  {
   "id": "1.16-nameAll-beside-another-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/KnownHosts.java",
     "NOT EXISTS (SELECT 1 FROM runworker.work_run o WHERE o.held_by=? AND o.held_on<>?)",
     "(true OR NOT EXISTS (SELECT 1 FROM runworker.work_run o WHERE o.held_by=? AND o.held_on<>?))"
    ]
   ],
   "expect": [
    "HeldHostsTest.aSecondHostNamesNothing"
   ]
  },
  {
   "id": "1.19-any-unit-is-made-here",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "|| publication.checkpointReadable(unit)",
     "|| true"
    ]
   ],
   "expect": [
    "HeldHostsTest.aPublisherOfAStoredBuildDoesNotSayWhereTheBuildWasMade"
   ]
  },
  {
   "id": "1.38-nameAll-asks-every-arm",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/KnownHosts.java",
     "WHERE o.held_by=? AND o.held_on<>?",
     "WHERE (true OR o.held_by=?) AND o.held_on<>?"
    ]
   ],
   "expect": [
    "HeldHostsTest.namesTheOldRowsOfItsArm"
   ]
  },
  {
   "id": "1.5-retired-ignores-released",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldRemovals.java",
     "if (worker.store.released(id)) {\n            worker.leases.release(id);\n            LiveSecrets",
     "worker.store.released(id);\n        if (true) {\n            worker.leases.release(id);\n            LiveSecrets"
    ]
   ],
   "expect": [
    "TwoHostsRowsTest.anotherHostDoesNotRecordARetiredOrAPublishedBuildAsRemoved"
   ]
  },
  {
   "id": "1.6-published-ignores-released",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldRemovals.java",
     "if (worker.store.released(id)) {\n            worker.leases.release(id);\n        }",
     "worker.store.released(id);\n        if (true) {\n            worker.leases.release(id);\n        }"
    ]
   ],
   "expect": [
    "TwoHostsRowsTest.anotherHostDoesNotRecordARetiredOrAPublishedBuildAsRemoved"
   ]
  }
 ]
};

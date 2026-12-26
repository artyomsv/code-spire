export const G={
 "worker": [
  {
   "id": "764.17-guest-is-not-expected",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "expect": [
    "TwoHostsGuestGuardsTest.aPublisherThatIsLeftAfterThePushIsRemovedByTheNextWorkerOfItsHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestRows.java",
     "            ps.executeUpdate();\n",
     ""
    ]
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
    "TwoHostsGiveBackTest.aPublicationOfAnOlderWorkerIsNotEndedByAnotherHost",
    "aHostThatKeepsItsUnitsEndsNoPublicationOfAnotherHost"
   ]
  },
  {
   "id": "2.29-no-other-host-in-the-list",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "\n                OR (published_on<>? AND held_by=? AND\n            \"\"\" + LONG_SILENT + \"))\\n\";",
     "\n                )\n            \"\"\";"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "host.id(), host.arm(), stale, asking.leases.ownerId(), host.id(), host.armOfDropped(), stale, stale}",
     "host.id(), host.arm(), stale, asking.leases.ownerId()}"
    ]
   ],
   "expect": [
    "aPublicationOfALostHost"
   ]
  },
  {
   "id": "2.30-every-arm-ends-a-lost-one",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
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
  },
  {
   "id": "2.32-long-silent-ignores-the-lease",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "AND NOT EXISTS (SELECT 1 FROM runworker.run_lease l WHERE l.run_id=work_run.run_id AND l.heartbeat_at >= %1$s))",
     "AND %1$s IS NOT NULL)"
    ]
   ],
   "expect": [
    "aSilentPublicationIsNotEndedBeforeTheLongTime"
   ]
  },
  {
   "id": "2.56-name-all-leaves-the-publication",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "SET held_on=COALESCE(held_on,?),\n                    published_on=CASE WHEN state='publishing' THEN COALESCE(published_on,?)",
     "SET held_on=COALESCE(held_on,?),\n                    published_on=CASE WHEN state='publishing' THEN CASE WHEN ? = '' THEN '' ELSE published_on END"
    ]
   ],
   "expect": [
    "namesTheHostOfAnOpenPublicationToo"
   ]
  },
  {
   "id": "2.57-name-all-skips-the-row-after-a-rollback",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "(held_on IS NULL OR (state='publishing' AND published_on IS NULL)) AND held_by",
     "held_on IS NULL AND held_by"
    ]
   ],
   "expect": [
    "namesTheHostOfAnOpenPublicationToo"
   ]
  },
  {
   "id": "2.58-name-leaves-the-publication-MAY-SURVIVE",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "SET held_on=?,\n                    published_on=CASE WHEN state='publishing' THEN COALESCE(published_on,?)",
     "SET held_on=?,\n                    published_on=CASE WHEN state='publishing' THEN CASE WHEN ? = '' THEN '' ELSE published_on END"
    ]
   ],
   "expect": [
    "aPublicationOfAnOlderWorkerIsNotEndedByAnotherHost"
   ]
  },
  {
   "id": "2.27+28-both",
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
   "id": "764.27-nameAll-has-no-seventh-value",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "KnownHostsTest",
    "HeldHostsTest"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "            ps.setString(7, host.id());\n            return ps.executeUpdate();\n",
     "            return ps.executeUpdate();\n"
    ]
   ]
  }
 ],
 "guide": [
  {
   "id": "764.18-repair-takes-a-build-that-has-a-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.aBuildWithoutAHostIsListedAndGetsOne"
   ],
   "edits": [
    [
     "deploy/README.md",
     "UPDATE runworker.work_run SET held_on='<host>' WHERE run_id='<run_id>' AND held_on IS NULL;",
     "UPDATE runworker.work_run SET held_on='<host>' WHERE run_id='<run_id>';"
    ]
   ]
  },
  {
   "id": "6.29-new-name-without-the-schema",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.aHostGetsItsNewName"
   ],
   "edits": [
    [
     "deploy/README.md",
     "UPDATE orchestrator.factory_run SET held_host='<new>'",
     "UPDATE factory_run SET held_host='<new>'"
    ]
   ]
  },
  {
   "id": "764.25-dropped-build-is-listed",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.aBuildWithoutAHostIsListedAndGetsOne"
   ],
   "edits": [
    [
     "deploy/README.md",
     "\n  AND (handoff_dropped_at IS NULL OR held_by <> 'DOCKER');",
     ";"
    ]
   ]
  }
 ]
};

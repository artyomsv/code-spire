export const G={
 "fresh": [
  {
   "id": "2.59-host-of-the-disk-is-ignored",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
   "expect": [
    "OtherHostsPublicationTest.aPublicationFromTheDiskThatNamesNoHostIsLeftToTheHostOfTheBuild",
    "OtherHostsPublicationTest.aStoredBuildThatIsPublishedFromTheDiskAndNamesNoHostIsLeftToItsHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "\" AND (\" + PUBLISHER_MAY_BE_HERE + \" OR \"",
     "\" AND (true OR \" + PUBLISHER_MAY_BE_HERE + \" OR \""
    ]
   ]
  },
  {
   "id": "2.60-long-silence-ends-nothing",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
   "expect": [
    "OtherHostsPublicationTest.aLongSilenceEndsAPublicationThatNamesNoHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "PUBLISHER_MAY_BE_HERE + \" OR \" + HeldBuildRows.LONG_SILENT",
     "PUBLISHER_MAY_BE_HERE + \" OR false AND \" + HeldBuildRows.LONG_SILENT"
    ]
   ]
  },
  {
   "id": "2.61-own-host-has-it-not",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
   "expect": [
    "OtherHostsPublicationTest.aPublicationFromTheDiskThatNamesNoHostIsLeftToTheHostOfTheBuild",
    "OtherHostsPublicationTest.aStoredBuildThatIsPublishedFromTheDiskAndNamesNoHostIsLeftToItsHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "IS_NOT_KNOWN_ELSEWHERE = \"(\" + HeldHosts.IS_HERE",
     "IS_NOT_KNOWN_ELSEWHERE = \"((\" + HeldHosts.IS_HERE + \" AND false)\""
    ]
   ]
  },
  {
   "id": "2.62-no-host-is-nobodys",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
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
   "id": "2.63-store-is-left-to-the-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
   "expect": [
    "OtherHostsPublicationTest.aPublicationFromAStoreIsSettledByAnyHostWhenItNamesNone"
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
   "id": "2.64-place-is-ignored",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
   "expect": [
    "OtherHostsPublicationTest.aStoredBuildThatIsPublishedFromTheDiskAndNamesNoHostIsLeftToItsHost"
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
   "id": "2.27-settles-by-the-arm-alone",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "COALESCE(published_on=?,held_by=?)",
     "held_by=?"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "{host.id(), host.arm(), asking",
     "{host.arm(), asking"
    ]
   ],
   "expect": [
    "TwoHostsGiveBackTest.aPublicationOfAnOlderWorkerIsNotEndedByAnotherHost",
    "aHostThatKeepsItsUnitsEndsNoPublicationOfAnotherHost"
   ]
  },
  {
   "id": "2.27+28-both",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "COALESCE(published_on=?,held_by=?)",
     "held_by=?"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "{host.id(), host.arm(), asking",
     "{host.arm(), asking"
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
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "\n                ))) OR (published_on<>? AND held_by=? AND\n            \"\"\" + HeldBuildRows.LONG_SILENT + \"))\\n\";",
     "\n                ))))\n            \"\"\";"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     ",\n                host.id(), host.armOfDropped(), stale, stale};",
     "};"
    ]
   ],
   "expect": [
    "aPublicationOfALostHost"
   ]
  },
  {
   "id": "2.30-every-arm-ends-a-lost-one",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "host.armOfDropped(), stale, stale}",
     "host.arm(), stale, stale}"
    ]
   ],
   "expect": [
    "aHostThatKeepsItsUnitsEndsNoPublicationOfAnotherHost"
   ]
  },
  {
   "id": "2.31-long-silent-ignores-the-row",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "(updated_at < %1$s",
     "(%1$s IS NOT NULL"
    ]
   ],
   "expect": [
    "aSilentPublicationIsNotEndedBeforeTheLongTime"
   ]
  },
  {
   "id": "2.32-long-silent-ignores-the-lease",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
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
   "id": "2.58-name-leaves-the-publication-MAY-SURVIVE",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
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
   "id": "764.r3.6-part-2-every-host-forgets-the-permit",
   "expect": [
    "NamedMeanwhileTest.aPermitThatWasGivenBackIsNotForgottenByAHostThatIsNotItsOwn"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/LeftPermits.java",
     "permit_id=NULL WHERE \" + IS_LEFT_HERE + \" AND",
     "permit_id=NULL WHERE (true OR \" + IS_LEFT_HERE + \") AND"
    ]
   ],
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest"
  }
 ]
};

export const G={
 "fresh": [
  {
   "id": "2.70-claim-takes-a-lost-one",
   "expect": [
    "NamedMeanwhileTest.aLongSilenceDoesNotLetAnotherHostClaimIt"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "MAY_BE_TAKEN_OVER + \" FOR UPDATE\"",
     "\"(\" + MAY_BE_TAKEN_OVER + \" OR \" + MAY_BE_LOST + \") FOR UPDATE\""
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "            bind(ps, 2, settling(asking, Timestamp.from(staleBefore)));\n",
     "            bind(ps, 2, settling(asking, Timestamp.from(staleBefore)));\n            bind(ps, 10, losing(asking.host, Timestamp.from(staleBefore)));\n"
    ]
   ],
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest"
  },
  {
   "id": "2.71-named-row-gets-no-guest",
   "expect": [
    "TwoHostsGiveBackTest.aRecoveryOfARowThatTheStartNamedExpectsItsPublisher"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "(published_on=? OR (",
     "(false AND published_on=? OR ("
    ]
   ],
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest"
  },
  {
   "id": "2.72-steady-in-a-gap",
   "expect": [
    "HeartbeatLivenessTest.aWorkerIsNotSteadyInAGapPastTheLimit"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeartbeatLiveness.java",
     " && !overLimit(age())",
     ""
    ]
   ],
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest"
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
     " + \" OR \" + MAY_BE_LOST + \"\"\"",
     " + \"\"\""
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "        bind(ps, 1 + abandoning.length + settling(asking, stale).length, losing(asking.host, stale));\n",
     ""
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
   "id": "764.r3.2-claim-does-not-lock-the-row",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
   "expect": [
    "NamedMeanwhileTest.aClaimDoesNotPassANameThatIsBeingWritten"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "MAY_BE_TAKEN_OVER + \" FOR UPDATE\"",
     "MAY_BE_TAKEN_OVER"
    ]
   ]
  },
  {
   "id": "2.65-recovery-names-nothing",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
   "expect": [
    "TwoHostsGiveBackTest.aRecoveryThatMakesThePublisherNamesItsHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunStore.java",
     " && UnfinishedRows.namesThePublisher(c,host,runId)",
     ""
    ]
   ]
  },
  {
   "id": "2.66-recovery-makes-no-guest",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
   "expect": [
    "TwoHostsGiveBackTest.aRecoveryThatMakesThePublisherNamesItsHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "                GuestRows.expect(claim, host, runId);\n",
     ""
    ]
   ]
  },
  {
   "id": "2.67-started-one-is-named",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
   "expect": [
    "TwoHostsGiveBackTest.aRecoveryThatCannotMakeThePublisherNamesNoHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "AND publisher_started_at IS NULL ",
     ""
    ]
   ]
  },
  {
   "id": "2.68-one-from-the-disk-is-named",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
   "expect": [
    "TwoHostsGiveBackTest.aRecoveryThatCannotMakeThePublisherNamesNoHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "permit_issued_at IS NOT NULL AND publish_from IS DISTINCT FROM 'DISK'",
     "permit_issued_at IS NOT NULL"
    ]
   ]
  },
  {
   "id": "2.69-permit-without-a-time-is-named",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
   "expect": [
    "TwoHostsGiveBackTest.aRecoveryThatCannotMakeThePublisherNamesNoHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "AND permit_issued_at IS NOT NULL ",
     ""
    ]
   ]
  },
  {
   "id": "2.52-lost-although-just-back",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedWork.java",
     "if (worker.liveness.isSteadyFor(Duration.ofSeconds(worker.staleAfterSeconds))) {",
     "if (true) {"
    ]
   ],
   "expect": [
    "aWorkerThatJustCameBackCallsNoOtherHostLost"
   ]
  },
  {
   "id": "2.53-gap-keeps-the-steady-time",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeartbeatLiveness.java",
     " || overLimit(Duration.between(before, now))",
     ""
    ]
   ],
   "expect": [
    "aGapPastTheLimitStartsTheSteadyTimeAgain"
   ]
  },
  {
   "id": "2.54-every-heartbeat-starts-again",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeartbeatLiveness.java",
     "if (before == null || steadySince.get() == null || overLimit(Duration.between(before, now))) {",
     "if (true) {"
    ]
   ],
   "expect": [
    "aWorkerIsSteadyOnceItWroteHeartbeatsForThatLong"
   ]
  }
 ]
};

export const G={
 "worker2a": [
  {
   "id": "2.1-check-expects-no-guest",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkVerifyStore.java",
     "        GuestRows.expect(c, host, command.runId());\n",
     ""
    ]
   ],
   "expect": [
    "anotherHostChecksAStoredBuildAndRemovesItsOwnContainers"
   ]
  },
  {
   "id": "2.2-check-names-no-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkVerifyStore.java",
     "insert.setString(5, host.id());",
     "insert.setString(5, null);"
    ]
   ],
   "expect": [
    "anotherHostChecks",
    "aFinishedCheckOfAnotherHostDoesNotHoldBackTheNextUser"
   ]
  },
  {
   "id": "2.3-permit-expects-no-guest",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkPublicationClaims.java",
     "        GuestRows.expect(c, host, request.runId());\n",
     ""
    ]
   ],
   "expect": [
    "aWorkerThatDiedAfterItsClaimLeavesAGuestRowThatTheNextOneClears"
   ]
  },
  {
   "id": "2.4-permit-names-no-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkPublicationClaims.java",
     "ps.setString(4, host.id());",
     "ps.setString(4, null);"
    ]
   ],
   "expect": [
    "aHostDoesNotEndThePublicationOfAnotherHost"
   ]
  },
  {
   "id": "2.5-guest-without-a-store",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestRows.java",
     "run_id=? AND stored_at IS NOT NULL AND held_by=?",
     "run_id=? AND held_by=?"
    ]
   ],
   "expect": [
    "aBuildThatNoStoreHasGetsNoGuestRow"
   ]
  },
  {
   "id": "2.6-guest-on-every-arm",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestRows.java",
     "ps.setString(3, host.armOfDropped());",
     "ps.setString(3, host.arm());"
    ]
   ],
   "expect": [
    "aHostThatKeepsItsUnitsHasNoGuests"
   ]
  },
  {
   "id": "2.7-no-guest-on-the-own-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestRows.java",
     "stored_at IS NOT NULL AND held_by=?",
     "stored_at IS NOT NULL AND held_by=? AND held_on<>?"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestRows.java",
     "ps.setString(3, host.armOfDropped());",
     "ps.setString(3, host.armOfDropped());\n            ps.setString(4, host.id());"
    ]
   ],
   "expect": [
    "aDroppedBuildThatItsOwnHostChecked",
    "aDroppedBuildThatItsOwnHostPublished"
   ]
  },
  {
   "id": "2.8-removable-while-publishing",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestRows.java",
     " AND r.state<>'publishing'",
     ""
    ]
   ],
   "expect": [
    "aGuestIsNotRemovedWhileItsPublicationIsOpen",
    "aPublicationUnderTheOldNameKeepsTheGuest"
   ]
  },
  {
   "id": "2.10-removable-with-its-disk",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestRows.java",
     "            AND NOT (COALESCE(r.held_on,g.host)=g.host AND %s)\n",
     ""
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestRows.java",
     ".formatted(IS_ON_A_DISK, ",
     ".formatted("
    ]
   ],
   "expect": [
    "theGuestRowOfTheBuildingHostNeverRemovesABuildThatIsStillOnItsDisk"
   ]
  },
  {
   "id": "2.11-released-is-not-asked",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestRows.java",
     " AND r.released_at IS NULL)",
     ")"
    ]
   ],
   "expect": [
    "aBuildThatItsOwnHostPublishedAndReleasedLeavesNoGuestRow"
   ]
  },
  {
   "id": "2.12-removable-while-checked",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestRows.java",
     "            AND NOT EXISTS (SELECT 1 FROM runworker.work_verify v\n                WHERE v.run_id=g.run_id AND v.state='running' AND (COALESCE(v.ran_on,g.host)=g.host OR NOT (%s)))\n",
     "            AND CAST(? AS double precision) IS NOT NULL\n"
    ]
   ],
   "expect": [
    "aGuestIsNotRemovedWhileItsCheckRuns"
   ]
  },
  {
   "id": "2.13-removes-without-the-lock",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestRows.java",
     "BuildTransaction.underTheLock(dataSource, guest.runId(), c -> {",
     "BuildTransaction.committed(dataSource, c -> {"
    ]
   ],
   "expect": [
    "aGuestStaysWhileSomebodyHasTheLockOfItsBuild"
   ]
  },
  {
   "id": "2.14-forgets-before-the-removal",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestRows.java",
     "return isRemovable(c, guest) && removal.test(guest) && isForgotten(c, guest);",
     "if (!isRemovable(c, guest)) {\n                    return false;\n                }\n                try (Connection own = dataSource.getConnection()) {\n                    isForgotten(own, guest);\n                }\n                return removal.test(guest);"
    ]
   ],
   "expect": [
    "aRefusalOfTheDaemonKeepsTheRow"
   ]
  },
  {
   "id": "2.15-removes-without-asking-again",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestRows.java",
     "return isRemovable(c, guest) && removal.test(guest) && isForgotten(c, guest);",
     "return removal.test(guest) && isForgotten(c, guest);"
    ]
   ],
   "expect": [
    "aGuestWhoseCheckBeganAfterTheListIsNotRemoved"
   ]
  },
  {
   "id": "2.16-removes-in-a-stop",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestUnits.java",
     "isOver || worker.registry.isStopping() || ",
     "isOver || "
    ]
   ],
   "expect": [
    "aStoppingWorkerRemovesNoGuest"
   ]
  },
  {
   "id": "2.17-removes-what-a-thread-has",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestUnits.java",
     "if (worker.registry.isExecuting(guest.runId())) {",
     "if (false) {"
    ]
   ],
   "expect": [
    "aGuestIsNotRemovedWhileAThreadHereHasTheRun"
   ]
  },
  {
   "id": "2.18-recovery-removes-no-guest",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunWorker.java",
     "        removals.guests();\n",
     ""
    ]
   ],
   "expect": [
    "anotherHostChecks",
    "aPublisherThatWasGivenBackIsRemovedAfterAnotherHostTookTheNextPermit"
   ]
  },
  {
   "id": "2.19-owed-checks-of-every-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "                    AND (ran_on IS NULL OR ran_on=?) ORDER BY created_at\n",
     "                    ORDER BY created_at\n"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "            ps.setString(1, heldRunId);\n            ps.setString(2, host.id());\n",
     "            ps.setString(1, heldRunId);\n"
    ]
   ],
   "expect": [
    "aFinishedCheckOfAnotherHostDoesNotHoldBackTheNextUser"
   ]
  },
  {
   "id": "2.20-owed-checks-need-a-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "(ran_on IS NULL OR ran_on=?)",
     "ran_on=?"
    ]
   ],
   "expect": [
    "aWorkerOfAnotherArmLeavesTheRemovalOwed"
   ]
  },
  {
   "id": "2.21-cleaned-ignores-the-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildUsers.java",
     "COALESCE(v.ran_on=?,NOT EXISTS (",
     "NOT EXISTS ("
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildUsers.java",
     "r.held_by<>?))",
     "r.held_by<>?)"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildUsers.java",
     "            ps.setString(2, host.id());\n            ps.setString(3, runtime.type().name());\n",
     "            ps.setString(2, runtime.type().name());\n"
    ]
   ],
   "expect": [
    "aHostNeverRecordsTheCheckOfAnotherHostAsRemoved"
   ]
  },
  {
   "id": "2.22-cleaned-ignores-the-arm",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildUsers.java",
     "COALESCE(v.ran_on=?,NOT EXISTS (\n                        SELECT 1 FROM runworker.work_run r WHERE r.run_id=v.run_id AND r.held_by<>?))",
     "COALESCE(v.ran_on=?,true)"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildUsers.java",
     "            ps.setString(3, runtime.type().name());\n",
     ""
    ]
   ],
   "expect": [
    "aWorkerOfAnotherArmLeavesTheRemovalOwed"
   ]
  },
  {
   "id": "2.23-endable-ignores-the-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkVerifyStore.java",
     "COALESCE(ran_on=?,\" + HeldBuildRows.CHECKED_BUILD_HELD_BY + \"=?,true)",
     "COALESCE(\" + HeldBuildRows.CHECKED_BUILD_HELD_BY + \"=?,true)"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkVerifyStore.java",
     "leases.ownerId(), (double) staleAfterSeconds, host.id(), arm.name()",
     "leases.ownerId(), (double) staleAfterSeconds, arm.name()"
    ]
   ],
   "expect": [
    "aHostEndsOnlyItsOwnSilentChecks"
   ]
  },
  {
   "id": "2.24-endable-ignores-the-arm",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkVerifyStore.java",
     "COALESCE(ran_on=?,\" + HeldBuildRows.CHECKED_BUILD_HELD_BY + \"=?,true)",
     "COALESCE(ran_on=?,true)"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkVerifyStore.java",
     "leases.ownerId(), (double) staleAfterSeconds, host.id(), arm.name()",
     "leases.ownerId(), (double) staleAfterSeconds, host.id()"
    ]
   ],
   "expect": [
    "aSilentCheckOfTheOtherArmIsLeftToThatArm"
   ]
  },
  {
   "id": "2.25-leftByAll-ignores-the-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkVerifyStore.java",
     "COALESCE(ran_on=?,\" + HeldBuildRows.CHECKED_BUILD_HELD_BY + \"=?)\"",
     "\" + HeldBuildRows.CHECKED_BUILD_HELD_BY + \"=?\""
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkVerifyStore.java",
     "NOBODY_ENDS_IT, host.id(), arm.name()",
     "NOBODY_ENDS_IT, arm.name()"
    ]
   ],
   "expect": [
    "aHostEndsOnlyItsOwnSilentChecks"
   ]
  },
  {
   "id": "2.26-leftByAll-ignores-the-arm",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkVerifyStore.java",
     "COALESCE(ran_on=?,\" + HeldBuildRows.CHECKED_BUILD_HELD_BY + \"=?)\"",
     "COALESCE(ran_on=?,true)\""
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkVerifyStore.java",
     "NOBODY_ENDS_IT, host.id(), arm.name()",
     "NOBODY_ENDS_IT, host.id()"
    ]
   ],
   "expect": [
    "aCheckOfAnotherArmsBuildIsLeftAlone"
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
   "id": "2.28-no-lost-publication",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedWork.java",
     "            LostPublication lost = new LostPublication(worker);\n            if (lost.isOf(held)) {\n                if (worker.liveness.isSteadyFor(Duration.ofSeconds(worker.staleAfterSeconds))) {\n                    lost.end(held, horizon);\n                }\n                return; // Before any look for a unit: this host has none, and finding none says nothing.\n            }\n",
     ""
    ]
   ],
   "expect": [
    "aPublicationOfALostHostThatWasStartedEndsAndTheHolderReleases"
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
   "id": "2.31-long-silent-ignores-the-row",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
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
   "id": "2.33-end-does-not-ask-the-silence",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PublicationPlaces.java",
     "final_result IS NULL AND\n                \"\"\" + HeldBuildRows.LONG_SILENT + (claimed",
     "final_result IS NULL\n                \"\"\" + (claimed"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PublicationPlaces.java",
     "                    ps.setTimestamp(6, Timestamp.from(staleBefore));\n                    ps.setTimestamp(7, Timestamp.from(staleBefore));\n",
     ""
    ]
   ],
   "expect": [
    "aHostThatComesBackBeforeTheEndKeepsItsPublication"
   ]
  }
 ],
 "worker2b": [
  {
   "id": "2.34-end-does-not-ask-the-mark",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PublicationPlaces.java",
     "(claimed.mayHavePushed() ? \"\" : \" AND publisher_started_at IS NULL\")",
     "\"\""
    ]
   ],
   "expect": [
    "aMarkThatComesMeanwhileRefusesTheEndThatSaysNothingWasPushed"
   ]
  },
  {
   "id": "2.35-end-without-the-lock",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PublicationPlaces.java",
     "BuildTransaction.underTheLock(dataSource, permit.runId(), c -> {\n                try (PreparedStatement ps = c.prepareStatement(sql)) {\n                    ps.setBytes(1, result);",
     "BuildTransaction.committed(dataSource, c -> {\n                try (PreparedStatement ps = c.prepareStatement(sql)) {\n                    ps.setBytes(1, result);"
    ]
   ],
   "expect": [
    "theEndWaitsForWhoeverHasTheBuild"
   ]
  },
  {
   "id": "2.36-never-may-have-pushed",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/LostPublication.java",
     "boolean mayHavePushed = worker.places.of(held.permit()).filter(PublicationPlaces.Chosen::isStarted).isPresent();",
     "boolean mayHavePushed = false;"
    ]
   ],
   "expect": [
    "aPublicationOfALostHostThatWasStarted"
   ]
  },
  {
   "id": "2.37-always-may-have-pushed",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/LostPublication.java",
     "boolean mayHavePushed = worker.places.of(held.permit()).filter(PublicationPlaces.Chosen::isStarted).isPresent();",
     "boolean mayHavePushed = true;"
    ]
   ],
   "expect": [
    "aPublicationOfALostHostThatWasNotStarted"
   ]
  },
  {
   "id": "2.38a-renaming-without-held_on",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "Stream.of(\"UPDATE runworker.work_run SET held_on='%1$s' WHERE held_on='%2$s';\",\n                        ",
     "Stream.of("
    ]
   ],
   "expect": [
    "warnsWhenEveryOpenRowNamesAnotherHost",
    "theStatementsRun"
   ]
  },
  {
   "id": "2.38b-renaming-without-published_on",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "                        \"UPDATE runworker.work_run SET published_on='%1$s' WHERE published_on='%2$s';\",\n",
     ""
    ]
   ],
   "expect": [
    "warnsWhenEveryOpenRowNamesAnotherHost",
    "theStatementsRun"
   ]
  },
  {
   "id": "2.38c-renaming-without-ran_on",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "                        \"UPDATE runworker.work_verify SET ran_on='%1$s' WHERE ran_on='%2$s';\",\n",
     ""
    ]
   ],
   "expect": [
    "warnsWhenEveryOpenRowNamesAnotherHost",
    "theStatementsRun"
   ]
  },
  {
   "id": "2.38d-renaming-without-the-insert",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "                        \"INSERT INTO runworker.work_guest(host,run_id) SELECT '%1$s',run_id FROM runworker.work_guest\"\n                                + \" WHERE host='%2$s' ON CONFLICT DO NOTHING;\",\n",
     ""
    ]
   ],
   "expect": [
    "warnsWhenEveryOpenRowNamesAnotherHost",
    "theStatementsRun"
   ]
  },
  {
   "id": "2.38e-renaming-without-the-delete",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "                        \"DELETE FROM runworker.work_guest WHERE host='%2$s';\",\n",
     ""
    ]
   ],
   "expect": [
    "warnsWhenEveryOpenRowNamesAnotherHost",
    "theStatementsRun"
   ]
  },
  {
   "id": "2.39-removes-the-build-on-this-disk",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestUnits.java",
     "        if (guest.isOnADisk() && publication.checkpointReadable(unit)) {\n            return false;\n        }\n",
     ""
    ]
   ],
   "expect": [
    "aBuildThatIsOnThisDiskStaysWhateverNameItHas",
    "aDaemonThatDoesNotSay"
   ]
  },
  {
   "id": "2.40-asks-for-a-disk-that-is-dropped",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestUnits.java",
     "guest.isOnADisk() && ",
     ""
    ]
   ],
   "expect": [
    "aPublicationUnderTheOldNameKeepsTheGuest"
   ]
  },
  {
   "id": "2.41-forgets-without-a-removal",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestRows.java",
     "removal.test(guest)",
     "(removal.test(guest) || true)"
    ]
   ],
   "expect": [
    "aBuildThatIsOnThisDiskStays"
   ]
  },
  {
   "id": "2.42a-no-question-before-the-lock",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestUnits.java",
     "            publication.publicationHeld(unit);\n",
     ""
    ]
   ],
   "expect": [
    "theDaemonIsAskedOnceBeforeTheLock"
   ]
  },
  {
   "id": "2.42b-question-under-the-lock",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestUnits.java",
     "            publication.publicationHeld(unit);\n",
     ""
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestUnits.java",
     "        if (guest.isOnADisk()",
     "        publication.publicationHeld(unit);\n        if (guest.isOnADisk()"
    ]
   ],
   "expect": [
    "theDaemonIsAskedOnceBeforeTheLock"
   ]
  },
  {
   "id": "2.43-publication-of-another-name-is-nothing",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestRows.java",
     "r.state<>'publishing'",
     "(r.state<>'publishing' OR r.published_on<>g.host)"
    ]
   ],
   "expect": [
    "aPublicationUnderTheOldNameKeepsTheGuest"
   ]
  },
  {
   "id": "2.44-check-of-another-name-is-nothing",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestRows.java",
     "OR NOT (%s)))",
     "OR NOT (%s OR true)))"
    ]
   ],
   "expect": [
    "aCheckOfALivingWorkerWithTheOldNameKeepsTheGuest"
   ]
  },
  {
   "id": "2.45-silent-check-counts-for-ever",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestRows.java",
     "OR NOT (%s)))",
     "OR NOT (%s AND false)))"
    ]
   ],
   "expect": [
    "aCheckOfALivingWorkerWithTheOldNameKeepsTheGuest"
   ]
  },
  {
   "id": "2.46-check-without-a-host-is-nothing",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestRows.java",
     "COALESCE(v.ran_on,g.host)=g.host",
     "v.ran_on=g.host"
    ]
   ],
   "expect": [
    "aRunningCheckThatNamesNoHostKeepsTheGuest"
   ]
  },
  {
   "id": "2.47-pass-has-no-end",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestUnits.java",
     "isOver || worker",
     "worker"
    ]
   ],
   "expect": [
    "aPassWhoseTimeIsOverRemovesNothing"
   ]
  },
  {
   "id": "2.48-pass-goes-on-after-a-refusal",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestUnits.java",
     "tries again\", guest.runId());\n            return false;",
     "tries again\", guest.runId());\n            return true;"
    ]
   ],
   "expect": [
    "aPassEndsAtTheFirstRefusal"
   ]
  },
  {
   "id": "2.49a-guest-row-by-an-update",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "                        \"INSERT INTO runworker.work_guest(host,run_id) SELECT '%1$s',run_id FROM runworker.work_guest\"\n                                + \" WHERE host='%2$s' ON CONFLICT DO NOTHING;\",\n",
     ""
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "\"DELETE FROM runworker.work_guest WHERE host='%2$s';\"",
     "\"UPDATE runworker.work_guest SET host='%1$s' WHERE host='%2$s';\""
    ]
   ],
   "expect": [
    "theStatementsRunWhenABuildHasAGuestRowUnderBothNames"
   ]
  },
  {
   "id": "2.49b-insert-without-on-conflict",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     " ON CONFLICT DO NOTHING;",
     ";"
    ]
   ],
   "expect": [
    "theStatementsRunWhenABuildHasAGuestRowUnderBothNames"
   ]
  },
  {
   "id": "2.50-guest-row-ends-the-warning",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "if (builders.contains(host.id())) {",
     "if (builders.contains(host.id())\n                    || hosts(\"SELECT host FROM runworker.work_guest\").contains(host.id())) {"
    ]
   ],
   "expect": [
    "theStatementsRunWhenABuildHasAGuestRowUnderBothNames"
   ]
  },
  {
   "id": "2.51a-uses-without-publications",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "            SELECT published_on FROM runworker.work_run\n                WHERE held_by=? AND state='publishing' AND published_on IS NOT NULL\n            UNION SELECT v.ran_on",
     "            SELECT v.ran_on"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "host.arm(), host.arm(), host.arm()",
     "host.arm(), host.arm()"
    ]
   ],
   "expect": [
    "theWarningNamesAHostThatOnlyUsedBuilds"
   ]
  },
  {
   "id": "2.51b-uses-without-checks",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "            UNION SELECT v.ran_on FROM runworker.work_verify v JOIN runworker.work_run r ON r.run_id=v.run_id\n                WHERE r.held_by=? AND v.cleaned_at IS NULL AND v.ran_on IS NOT NULL\n",
     ""
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "host.arm(), host.arm(), host.arm()",
     "host.arm(), host.arm()"
    ]
   ],
   "expect": [
    "theWarningNamesAHostThatOnlyUsedBuilds"
   ]
  },
  {
   "id": "2.51c-uses-without-guests",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "            UNION SELECT g.host FROM runworker.work_guest g JOIN runworker.work_run r ON r.run_id=g.run_id\n                WHERE r.held_by=?\n",
     ""
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "host.arm(), host.arm(), host.arm()",
     "host.arm(), host.arm()"
    ]
   ],
   "expect": [
    "theWarningNamesAHostThatOnlyUsedBuilds"
   ]
  },
  {
   "id": "2.52-lost-although-just-back",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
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
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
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
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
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
  },
  {
   "id": "2.55-left-permit-of-any-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHosts*Test --tests *.HeldBuildUsersTest --tests *.OtherArmTest --tests *.LaneOffCheckTest --tests *.HeldHostsTest --tests *.RenamedHostTest --tests *.HeartbeatLivenessTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldBuildPublicationTest --tests *.TwoWorkers*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/LeftPermits.java",
     "AND COALESCE(published_on,held_on,?)=?",
     "AND (true OR COALESCE(published_on,held_on,?)=?)"
    ]
   ],
   "expect": [
    "TwoHostsGiveBackTest"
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
  }
 ],
 "worker34": [
  {
   "id": "3.3-ready-without-a-host",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/StoredWork.java",
     "place.at(worker.host.placeOf(place.kind() == HeldIn.Kind.STORE))",
     "place"
    ]
   ],
   "expect": [
    "StoredWorkPlaceTest"
   ]
  },
  {
   "id": "3.4-status-without-a-host",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/RunWorkerStatusReporter.java",
     "isStopping, host.id());",
     "isStopping, null);"
    ]
   ],
   "expect": [
    "RunWorkerStatusReporterTest"
   ]
  },
  {
   "id": "3.37-renaming-without-factory_run",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     ",\n                        \"UPDATE orchestrator.factory_run SET held_host='%1$s' WHERE held_host='%2$s';\"",
     ""
    ]
   ],
   "expect": [
    "theStatementsRunWhenABuildHasAGuestRowUnderBothNames"
   ]
  },
  {
   "id": "4.1-never-given-back",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/RunDispatcher.java",
     "            if (elsewhere.isGivenBack(message, command)) return RunExecution.DONE;\n",
     ""
    ]
   ],
   "expect": [
    "aCheckGoesBackAndRunsOnTheRightHost",
    "aPlanStepGoesBack",
    "aRetryGoesBack"
   ]
  },
  {
   "id": "4.2-listed-before-the-question",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/RunDispatcher.java",
     "            if (elsewhere.isGivenBack(message, command)) return RunExecution.DONE;\n            isListed = true;\n            // Told before the claim and until the result is sent: the orchestrator counts the slot of this worker by it.\n            laneWork.enter(command);\n            status.report();\n",
     "            isListed = true;\n            // Told before the claim and until the result is sent: the orchestrator counts the slot of this worker by it.\n            laneWork.enter(command);\n            status.report();\n            if (elsewhere.isGivenBack(message, command)) return RunExecution.DONE;\n"
    ]
   ],
   "expect": [
    "theGivenBackCommandIsNeverListed"
   ]
  },
  {
   "id": "4.3-acknowledged-first",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "        if (isSent(answer.orElseThrow())) {\n            RunExecution.ack(message);\n        }\n",
     "        RunExecution.ack(message);\n        isSent(answer.orElseThrow());\n"
    ]
   ],
   "expect": [
    "isNotAcknowledgedBeforeTheBrokerHasTheAnswer"
   ]
  },
  {
   "id": "4.4-acknowledged-unsent",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "        if (isSent(answer.orElseThrow())) {\n            RunExecution.ack(message);\n        }\n",
     "        isSent(answer.orElseThrow());\n        RunExecution.ack(message);\n"
    ]
   ],
   "expect": [
    "aDrainLeavesTheCommandToTheNextWorker"
   ]
  },
  {
   "id": "4.5-drain-is-not-asked",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "hand.isDraining() || ",
     ""
    ]
   ],
   "expect": [
    "aDrainLeavesTheCommandToTheNextWorker"
   ]
  },
  {
   "id": "4.6-stopping-worker-answers",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "        if (registry.isStopping()) {\n            return false; // Each kind of work leaves its command to the next worker by itself.\n        }\n",
     ""
    ]
   ],
   "expect": [
    "aStoppingWorkerAnswersNothing"
   ]
  },
  {
   "id": "4.7-claimed-goes-back",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "claims.taken(need.runId(), slot) || ",
     ""
    ]
   ],
   "expect": [
    "aClaimedCommandIsNotGivenBackAgain"
   ]
  },
  {
   "id": "4.8-dropped-is-asked",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "isReadFromAnyHost && row.isDropped() || ",
     ""
    ]
   ],
   "expect": [
    "afterTheDropAMissingObjectIsALostBuild"
   ]
  },
  {
   "id": "4.9-gone-object-is-whole",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "return stored.isWhole(need.heldRunId());",
     "return true;"
    ]
   ],
   "expect": [
    "aBuildWhoseObjectIsGoneGoesToTheHostThatHasItsDisk"
   ]
  },
  {
   "id": "4.10-stored-is-never-read",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "return stored.isWhole(need.heldRunId());",
     "return false;"
    ]
   ],
   "expect": [
    "aStoredDockerBuildIsTakenByAnyDockerHost"
   ]
  },
  {
   "id": "4.11-store-is-not-learned",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "        stored.learn(need.runId(), need.store()); // This worker may never have heard of the store.\n",
     ""
    ]
   ],
   "expect": [
    "theStoreOfTheCommandIsLearnedBeforeItIsAsked"
   ]
  },
  {
   "id": "4.12-any-arm-reads-the-store",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     " && host.armOfDropped() != null",
     ""
    ]
   ],
   "expect": [
    "anotherArmAndAnotherNamespaceGiveItBack"
   ]
  },
  {
   "id": "4.13-arm-is-not-asked",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "        if (!host.arm().equals(row.arm())) {\n            return false;\n        }\n",
     ""
    ]
   ],
   "expect": [
    "anotherArmAndAnotherNamespaceGiveItBack"
   ]
  },
  {
   "id": "4.14a-released-has-a-place",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     " AND released_at IS NULL",
     ""
    ]
   ],
   "expect": [
    "aReleasedBuildIsStillMissing"
   ]
  },
  {
   "id": "4.14b-release-pending-has-a-place",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     " AND NOT release_pending",
     ""
    ]
   ],
   "expect": [
    "aReleasedBuildIsStillMissing"
   ]
  },
  {
   "id": "4.15-permit-is-declined-again",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "        if (isSaidBefore(request.runId())) {\n            return true;\n        }\n",
     ""
    ]
   ],
   "expect": [
    "aPermitForSuchABuildIsDeclinedOnceAndThenLeftToItsHost"
   ]
  },
  {
   "id": "4.16-declined-before-the-report",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "        if (!results.report(answer.orElseThrow())) {\n",
     "        declined.decline(request, RunWorkStoreUnavailable.HELD_ELSEWHERE);\n        if (!results.report(answer.orElseThrow())) {\n"
    ]
   ],
   "expect": [
    "aPermitIsNotDeclinedBeforeTheBrokerHasThePlace"
   ]
  },
  {
   "id": "4.17-publishing-is-answered",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     ".filter(Row::isReady)",
     ""
    ]
   ],
   "expect": [
    "aBuildThatIsBeingPublishedIsNotAnswered"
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
   "id": "4.28-disk-is-not-asked",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     " || isOnThisDisk(need.heldRunId(), row)",
     ""
    ]
   ],
   "expect": [
    "aBuildOfTheOldNameIsStillPublished",
    "aBuildOfTheOldNameIsStillCheckedAndContinued"
   ]
  },
  {
   "id": "4.29-stored-is-not-asked-on-disk",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "return runtime.discoverUnits()",
     "return !row.isStored() && runtime.discoverUnits()"
    ]
   ],
   "expect": [
    "aBuildOfTheOldNameIsStillPublished",
    "aBuildOfTheOldNameIsStillCheckedAndContinued"
   ]
  },
  {
   "id": "4.30-silent-runtime-throws",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "                    row.host());\n            return false;",
     "                    row.host());\n            throw unanswered;"
    ]
   ],
   "expect": [
    "aDaemonThatDoesNotSayWhetherTheBuildIsHereGivesItBack"
   ]
  },
  {
   "id": "4.31-stop-in-the-question",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "        if (registry.isStopping()) {\n            return true; // The stop may have cut the question to the store, and the answer would then name too few hosts.\n        }\n",
     ""
    ]
   ],
   "expect": [
    "aStopDuringTheQuestionToTheStoreNamesNoPlace"
   ]
  },
  {
   "id": "4.32-stop-in-the-question-of-a-permit",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "        if (registry.isStopping()) {\n            return true; // As in isGivenBack. The stop hands the permit back without a place.\n        }\n",
     ""
    ]
   ],
   "expect": [
    "aStopDuringTheQuestionToTheStoreNamesNoPlace"
   ]
  },
  {
   "id": "4.33-stop-goes-on-trying",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "registry.isStopping() || hand",
     "hand"
    ]
   ],
   "expect": [
    "aStopLeavesTheCommandToTheNextWorker"
   ]
  },
  {
   "id": "4.34-cancelled-goes-back",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     " || claims.taken(need.runId(), RunDispatcher.CANCEL_SLOT)",
     ""
    ]
   ],
   "expect": [
    "aCancelledStepIsAnsweredByAnyHost"
   ]
  },
  {
   "id": "4.35-check-without-its-end",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "check.expiresAt()",
     "null"
    ]
   ],
   "expect": [
    "aCheckGoesBackAndRunsOnTheRightHost"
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
   "id": "4.42-own-host-is-elsewhere-MAY-SURVIVE",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     " && !row.host().equals(host.id())",
     ""
    ]
   ],
   "expect": [
    "theDrainedHostOfTheBuildStillGivesItsPermitBack",
    "isOnThisDisk"
   ]
  },
  {
   "id": "4.43-known-without-a-place-said",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     " && isSaidBefore(runId)",
     ""
    ]
   ],
   "expect": [
    "aDrainedWorkerLeavesThePermitsOfSuchABuildToItsHostToo"
   ]
  },
  {
   "id": "4.44-report-not-taken-is-an-answer",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereTest --tests *.HeldElsewherePermitTest --tests *.RenamedHostTest --tests *.RunWorkerStatusReporterTest --tests *.StoredWorkPlaceTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "throw new IllegalStateException(\"The broker did not take the place of a finished build\");",
     "return true;"
    ]
   ],
   "expect": [
    "aPermitIsNotDeclinedBeforeTheBrokerHasThePlace",
    "aPermitWhosePlaceTheBrokerNeverTakesGoesBackWhenItGetsLate"
   ]
  }
 ],
 "worker5": [
  {
   "id": "5.28-end-that-is-not-sent",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldPlacesTest --tests *.RenamedHostTest --tests *.ScheduledEmitterStartupTest --tests *.ScheduledWorkIsDeclaredTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     " AND ready_sent_at IS NOT NULL",
     ""
    ]
   ],
   "expect": [
    "aBuildWhoseEndIsNotSentIsNotNamed"
   ]
  },
  {
   "id": "5.29-guest-is-named",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldPlacesTest --tests *.RenamedHostTest --tests *.ScheduledEmitterStartupTest --tests *.ScheduledWorkIsDeclaredTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     "HeldHosts.isMadeHere(runtime, unit, build.isStored()) && ",
     ""
    ]
   ],
   "expect": [
    "aStoredBuildOnThisDiskIsNamedAndAGuestIsNot"
   ]
  },
  {
   "id": "5.30a-disk-place-by-the-store",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldPlacesTest --tests *.RenamedHostTest --tests *.ScheduledEmitterStartupTest --tests *.ScheduledWorkIsDeclaredTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     "return build.isOfThisHost() && !build.isLeftToItsHost() ? host.placeOf(build.isStored()) : host.id();",
     "return host.placeOf(build.isStored());"
    ]
   ],
   "expect": [
    "aStoredBuildOnThisDiskIsNamedAndAGuestIsNot"
   ]
  },
  {
   "id": "5.30b-disk-place-is-this-host",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldPlacesTest --tests *.RenamedHostTest --tests *.ScheduledEmitterStartupTest --tests *.ScheduledWorkIsDeclaredTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     "return build.isOfThisHost() && !build.isLeftToItsHost() ? host.placeOf(build.isStored()) : host.id();",
     "return host.id();"
    ]
   ],
   "expect": [
    "twoHostsNeverSayTwoThingsAboutOneBuild"
   ]
  },
  {
   "id": "5.31-build-of-another-host-is-named",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldPlacesTest --tests *.RenamedHostTest --tests *.ScheduledEmitterStartupTest --tests *.ScheduledWorkIsDeclaredTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     "unit != null && HeldHosts.isMadeHere(runtime, unit, build.isStored()) && ",
     ""
    ]
   ],
   "expect": [
    "itSaysThatTheBuildsOfTheOldNameAreHere"
   ]
  },
  {
   "id": "5.32-sweep-is-not-scheduled",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldPlacesTest --tests *.RenamedHostTest --tests *.ScheduledEmitterStartupTest --tests *.ScheduledWorkIsDeclaredTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     "    @Scheduled(every = \"${spire.run.held-retention-sweep}\", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,\n            skipExecutionIf = Scheduled.ApplicationNotRunning.class)\n",
     ""
    ]
   ],
   "expect": [
    "ScheduledWorkIsDeclaredTest",
    "ScheduledEmitterStartupTest"
   ]
  },
  {
   "id": "5.36-stored-is-not-told",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldPlacesTest --tests *.RenamedHostTest --tests *.ScheduledEmitterStartupTest --tests *.ScheduledWorkIsDeclaredTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     "if (tellOfTheStored(builds)) {",
     "if (true) {"
    ]
   ],
   "expect": [
    "aDroppedBuildIsReadByEachHostAndAnyWorkerSaysIt"
   ]
  },
  {
   "id": "5.37-own-name-is-never-told",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldPlacesTest --tests *.RenamedHostTest --tests *.ScheduledEmitterStartupTest --tests *.ScheduledWorkIsDeclaredTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     "AND NOT release_pending ORDER BY",
     "AND NOT release_pending AND held_on<>? ORDER BY"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     "            ps.setString(3, host.arm());\n",
     "            ps.setString(3, host.arm());\n            ps.setString(4, host.id());\n"
    ]
   ],
   "expect": [
    "aHostThatGotItsOldNameBackSaysItAgain"
   ]
  },
  {
   "id": "5.38-other-name-is-told-once",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldPlacesTest --tests *.RenamedHostTest --tests *.ScheduledEmitterStartupTest --tests *.ScheduledWorkIsDeclaredTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     "!build.isOfThisHost() || ",
     ""
    ]
   ],
   "expect": [
    "itSaysThatTheBuildsOfTheOldNameAreHere"
   ]
  },
  {
   "id": "5.39-broker-is-not-heard",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldPlacesTest --tests *.RenamedHostTest --tests *.ScheduledEmitterStartupTest --tests *.ScheduledWorkIsDeclaredTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     "        if (!results.report(new RunWorkHeldElsewhere(build.runId(), attempt, build.runId(), place, null))) {\n            return false;\n        }\n",
     "        results.report(new RunWorkHeldElsewhere(build.runId(), attempt, build.runId(), place, null));\n"
    ]
   ],
   "expect": [
    "aPlaceThatTheBrokerDidNotTakeIsSaidAgain"
   ]
  },
  {
   "id": "5.40-stored-is-of-each-host",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldPlacesTest --tests *.RenamedHostTest --tests *.ScheduledEmitterStartupTest --tests *.ScheduledWorkIsDeclaredTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     "build.isStored() && build.isDropped() && host",
     "build.isStored() && host"
    ]
   ],
   "expect": [
    "twoHostsNeverSayTwoThingsAboutOneBuild"
   ]
  },
  {
   "id": "5.49-left-build-is-of-the-store",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldPlacesTest --tests *.RenamedHostTest --tests *.ScheduledEmitterStartupTest --tests *.ScheduledWorkIsDeclaredTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPlaces.java",
     " && !build.isLeftToItsHost()",
     ""
    ]
   ],
   "expect": [
    "aBuildWhosePermitsAreLeftToItsHostKeepsThatPlaceUntilTheDiskIsGone"
   ]
  }
 ],
 "contract": [
  {
   "id": "3.1-contract-arm-alone-reads-nothing",
   "tests": ":spire-contract:test --rerun --tests *.HostPlaceTest --tests *.RunWorkHeldElsewhereWireTest",
   "edits": [
    [
     "spire-contract/src/main/java/dev/codespire/contract/store/HostPlace.java",
     " || !place.contains(\":\") && host.startsWith(place + \":\")",
     ""
    ]
   ],
   "expect": [
    "aBuildOfTheWholeArmIsReadByEachOfItsHosts",
    "aStoredBuildIsCheckedByTheOtherHost"
   ]
  },
  {
   "id": "3.2-contract-every-host-reads-all",
   "tests": ":spire-contract:test --rerun --tests *.HostPlaceTest --tests *.RunWorkHeldElsewhereWireTest",
   "edits": [
    [
     "spire-contract/src/main/java/dev/codespire/contract/store/HostPlace.java",
     "return place == null || host == null",
     "return true || place == null || host == null"
    ]
   ],
   "expect": [
    "aBuildOnADiskIsReadByItsHostOnly",
    "theCheckOfADiskBuildGoesToItsHost"
   ]
  },
  {
   "id": "4.27-type-without-a-name",
   "tests": ":spire-contract:test --rerun --tests *.HostPlaceTest --tests *.RunWorkHeldElsewhereWireTest",
   "edits": [
    [
     "spire-contract/src/main/java/dev/codespire/contract/event/RunResult.java",
     ",\n        @JsonSubTypes.Type(value = RunWorkHeldElsewhere.class, name = \"RunWorkHeldElsewhere\")",
     ""
    ]
   ],
   "expect": [
    "itTravelsUnderItsOwnName"
   ]
  }
 ],
 "orch34": [
  {
   "id": "3.1-orchestrator-arm-alone-reads-nothing",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-contract/src/main/java/dev/codespire/contract/store/HostPlace.java",
     " || !place.contains(\":\") && host.startsWith(place + \":\")",
     ""
    ]
   ],
   "expect": [
    "aBuildOfTheWholeArmIsReadByEachOfItsHosts",
    "aStoredBuildIsCheckedByTheOtherHost"
   ]
  },
  {
   "id": "3.2-orchestrator-every-host-reads-all",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-contract/src/main/java/dev/codespire/contract/store/HostPlace.java",
     "return place == null || host == null",
     "return true || place == null || host == null"
    ]
   ],
   "expect": [
    "aBuildOnADiskIsReadByItsHostOnly",
    "theCheckOfADiskBuildGoesToItsHost"
   ]
  },
  {
   "id": "3.5-broken-host-is-kept",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/RunWorkerStatusConsumer.java",
     "\n                || namesABrokenHost(status)) {",
     ") {"
    ]
   ],
   "expect": [
    "aStatusWithABrokenHostIsDroppedAndTheNextOneIsKept"
   ]
  },
  {
   "id": "3.6-host-is-not-updated",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/RunWorkers.java",
     ",\n                       host = EXCLUDED.host",
     ""
    ]
   ],
   "expect": [
    "theLastStatusNamesTheHost"
   ]
  },
  {
   "id": "3.7-broken-place-is-recorded",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunPlaces.java",
     "isKept && HostPlace.isValid(place.host()) ?",
     "isKept ?"
    ]
   ],
   "expect": [
    "aNameThatNoHostCanHaveIsNotKept"
   ]
  },
  {
   "id": "3.8-handover-always-in-the-total",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/SlotCount.java",
     "return isForSome ? Place.ON_ITS_HOST : Place.IN_THE_TOTAL;",
     "return Place.IN_THE_TOTAL;"
    ]
   ],
   "expect": [
    "aFinishedBuildOnADiskKeepsASlotOfItsOwnHost",
    "theHostOfAFinishedBuildKeepsTheSlotForItsCheck"
   ]
  },
  {
   "id": "3.9-place-read-by-all-on-a-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/SlotCount.java",
     "!isReadByAll(hosts, holder.place()) && ",
     ""
    ]
   ],
   "expect": [
    "aStoredOneKeepsASlotOfTheTotal",
    "whereEachWorkerReadsEveryBuildAllIsCountedAsBefore"
   ]
  },
  {
   "id": "3.10-no-reader-is-not-asked",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/SlotCount.java",
     " && readers(holder.place()).findAny().isPresent()",
     ""
    ]
   ],
   "expect": [
    "ofABuildWhoseHostIsAwayTheTotalKeepsTheSlot"
   ]
  },
  {
   "id": "3.11-finished-and-reserved-are-two",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkerLoad.java",
     "Math.max(finished, reserved)",
     "(finished + reserved)"
    ]
   ],
   "expect": [
    "theThreadOfAFinishedBuildAndTheSlotOfItsCheckAreOne"
   ]
  },
  {
   "id": "3.12-first-reader-keeps-the-slot",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/SlotCount.java",
     ".forEach(place -> mostFree(place).ifPresent(",
     ".forEach(place -> readers(place).sorted().findFirst().ifPresent("
    ]
   ],
   "expect": [
    "theOtherWorkerOfTheHostCanKeepTheSlot"
   ]
  },
  {
   "id": "3.13-target-of-any-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactorySlots.java",
     "return readers(place).max(",
     "return workers.stream().max("
    ]
   ],
   "expect": [
    "aRowForAHostGoesThereAlsoWhenAnotherOneHasMoreRoom"
   ]
  },
  {
   "id": "3.14-by-key-to-any-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/KnownPartitions.java",
     "        if (!usage.isReadByAll(place)) {\n            throw new NoRoomOnItsHost();\n        }\n",
     ""
    ]
   ],
   "expect": [
    "neverByKeyWhileAnotherHostTakesBuilds"
   ]
  },
  {
   "id": "3.15-never-by-key",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/KnownPartitions.java",
     "if (!usage.isReadByAll(place)) {",
     "if (true) {"
    ]
   ],
   "expect": [
    "byKeyWithOneHost",
    "byKeyWhenTheOtherWorkerTakesNoBuilds"
   ]
  },
  {
   "id": "3.16-claim-overfills-a-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactorySlots.java",
     "        if (now.usage().free(turn.place()) == 0) {\n            throw new NoRoomOnItsHost();\n        }\n",
     ""
    ]
   ],
   "expect": [
    "twoOrchestratorsDoNotOverfillAHost"
   ]
  },
  {
   "id": "3.17-full-host-row-is-first",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryOrder.java",
     " && found.usage().free(other.place()) > 0",
     ""
    ]
   ],
   "expect": [
    "aRowForAFullHostIsNotFirst"
   ]
  },
  {
   "id": "3.18-row-without-room-is-tried",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueue.java",
     "if (usage.free(row.place()) == 0) {",
     "if (false) {"
    ]
   ],
   "expect": [
    "aRowWithNoRoomOnItsHostDoesNotHoldBackTheNextOne"
   ]
  },
  {
   "id": "3.19-filled-place-is-tried-again",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueue.java",
     "} else if (full.contains(row.place())) {",
     "} else if (false) {"
    ]
   ],
   "expect": [
    "aClaimThatFindsNoRoomOnItsHostLetsThePassGoOn"
   ]
  },
  {
   "id": "3.20-null-place-is-full",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueue.java",
     "if (row.place() != null) { // Null",
     "if (true) { // Null"
    ]
   ],
   "expect": [
    "aRowThatDidNotSayItsHostDoesNotStopTheOtherOnesLikeIt"
   ]
  },
  {
   "id": "3.21-passed-by-is-not-settled",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueue.java",
     "Stream.concat(order.left().stream(), passedBy.stream())",
     "order.left().stream()"
    ]
   ],
   "expect": [
    "aCheckThatWasPassedByIsSettled"
   ]
  },
  {
   "id": "3.22-check-row-without-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueueRows.java",
     "SELECT 'CHECK' AS kind, e.attempt_id, e.work_item_id, w.repository_id, e.created_at, r.held_host",
     "SELECT 'CHECK' AS kind, e.attempt_id, e.work_item_id, w.repository_id, e.created_at, NULL::text"
    ]
   ],
   "expect": [
    "theCheckOfADiskBuildGoesToItsHost"
   ]
  },
  {
   "id": "3.23-build-row-without-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueueRows.java",
     "'FIRST_BUILD' END, e.attempt_id, e.work_item_id, w.repository_id, e.created_at, r.held_host",
     "'FIRST_BUILD' END, e.attempt_id, e.work_item_id, w.repository_id, e.created_at, NULL::text"
    ]
   ],
   "expect": [
    "theNextStepGoesToTheHostOfTheStepBefore",
    "aRetryGoesToTheHostOfTheBuildBefore"
   ]
  },
  {
   "id": "3.24-handover-without-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/SlotRows.java",
     "false, true, r.held_host\"",
     "false, true, NULL::text\""
    ]
   ],
   "expect": [
    "theHostOfAFinishedBuildKeepsTheSlotForItsCheck"
   ]
  },
  {
   "id": "3.25-claim-does-not-ask-the-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkRunDispatcher.java",
     "claim.turn().at(starts.placeOf(c,history))",
     "claim.turn()"
    ]
   ],
   "expect": [
    "theClaimAsksForTheHostItself"
   ]
  },
  {
   "id": "3.26-land-fix-has-a-start",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkStarts.java",
     "        if (WorkItemTransitions.entryMode(history).fixesPullRequest()) {\n            return Optional.empty();\n        }\n",
     ""
    ]
   ],
   "expect": [
    "aRetryInsideALandFixAsksNoStore"
   ]
  },
  {
   "id": "3.27-one-failure-ends-the-fill",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkStarts.java",
     "            try {\n                fill(row);\n            } catch (RuntimeException failure) {\n                LOG.errorf(failure, \"the start of the build of attempt %s is not known; the next pass tries again\", row.attempt());\n            }\n",
     "            fill(row);\n"
    ]
   ],
   "expect": [
    "aRowThatFailsDoesNotStopTheOtherOnes"
   ]
  },
  {
   "id": "3.28-stale-row-gets-a-start",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkStarts.java",
     "isCurrent ? startOf(c, history).orElse(null) : null",
     "startOf(c, history).orElse(null)"
    ]
   ],
   "expect": [
    "aStaleRowHasNoStart"
   ]
  },
  {
   "id": "3.29-no-absent-worker",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/SlotCount.java",
     "        if (claim == Claim.ORPHAN && !isReadByAll(hosts, hostOfOrphan(holder.id()))) {\n            return Place.OF_AN_ABSENT_WORKER;\n        }\n",
     ""
    ]
   ],
   "expect": [
    "theRunsOfAWorkerThatIsAwayTakeNoSlotOfAnotherHost",
    "everySmallStateOfTwoHostsKeepsThePromisesOnEachHost"
   ]
  },
  {
   "id": "3.30-absent-also-with-one-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/SlotCount.java",
     "claim == Claim.ORPHAN && !isReadByAll(hosts, hostOfOrphan(holder.id()))",
     "claim == Claim.ORPHAN"
    ]
   ],
   "expect": [
    "theyCountAgainstTheTotalWhenThereIsOneHost"
   ]
  },
  {
   "id": "3.31-absent-takes-no-slot",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/SlotCount.java",
     "        ofAbsentWorkers.forEach(host -> mostFree(host).ifPresent(id -> sent.merge(id, 1, Integer::sum)));\n",
     ""
    ]
   ],
   "expect": [
    "theyTakeTheSlotsOfTheOtherWorkerOfTheirHost"
   ]
  },
  {
   "id": "3.32-absent-is-reserved",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/SlotCount.java",
     "mostFree(host).ifPresent(id -> sent.merge(",
     "mostFree(host).ifPresent(id -> reserved.merge("
    ]
   ],
   "expect": [
    "aLeftRunAndTheThreadOfAFinishedBuildAreTwo"
   ]
  },
  {
   "id": "3.33-any-host-of-two",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/SlotCount.java",
     "return of.size() == 1 ? of.iterator().next() : null;",
     "return of.iterator().next();"
    ]
   ],
   "expect": [
    "aRunThatTwoHostsNameCountsAgainstTheTotal"
   ]
  },
  {
   "id": "3.34-arm-goes-first",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/SlotCount.java",
     ".sorted(Comparator.reverseOrder())",
     ".sorted()"
    ]
   ],
   "expect": [
    "aBuildOfOneHostGetsItsSlotBeforeABuildOfTheArm"
   ]
  },
  {
   "id": "3.35-wanted-slot-is-taken",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactorySlots.java",
     "                            .thenComparing(worker -> worker.free() == 0 || !isWanted(worker, place))\n",
     ""
    ]
   ],
   "expect": [
    "workForAnyHostLeavesTheSlotThatAWaitingRowNeeds"
   ]
  },
  {
   "id": "3.36-passed-by-stays-given",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.KnownPartitionsTest --tests *.RunHostStatusTest --tests *.SlotCountHostStatesTest --tests *.SlotCountHostTest --tests *.WorkBuildPlaceIT --tests *.WorkLandFixRetryStoreIT --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueue.java",
     "                    order.passedBy(row);\n",
     ""
    ]
   ],
   "expect": [
    "aRowThatWasPassedByGoesFirstWhenItsHostHasASlotAgain"
   ]
  },
  {
   "id": "4.19-saga-ignores-it",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunResultSaga.java",
     "        if (result instanceof RunWorkHeldElsewhere givenBack) {\n            misplaced.onHeldElsewhere(givenBack);\n            return;\n        }\n",
     ""
    ]
   ],
   "expect": [
    "aCheckWaitsAgainWithItsOldAge",
    "aBuildIsSentAgainWithTheSameRunId"
   ]
  },
  {
   "id": "4.20-place-is-not-learned",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkMisplaced.java",
     "                runs.heldAt(given.heldRunId(), given.place());\n",
     ""
    ]
   ],
   "expect": [
    "anOldRowLearnsItsPlace"
   ]
  },
  {
   "id": "4.21-broken-place-is-learned",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkMisplaced.java",
     "if (HostPlace.isValid(given.place())) {",
     "if (true) {"
    ]
   ],
   "expect": [
    "aBrokenPlaceIsNotStored"
   ]
  },
  {
   "id": "4.22a-keeps-expires_at",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkMisplaced.java",
     " expires_at = NULL,",
     ""
    ]
   ],
   "expect": [
    "aCheckWaitsAgainWithItsOldAge"
   ]
  },
  {
   "id": "4.22b-keeps-sent_at",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkMisplaced.java",
     " sent_at = NULL,",
     ""
    ]
   ],
   "expect": [
    "aCheckWaitsAgainWithItsOldAge"
   ]
  },
  {
   "id": "4.22c-keeps-sent_limit_seconds",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkMisplaced.java",
     " sent_limit_seconds = NULL,",
     ""
    ]
   ],
   "expect": [
    "aCheckWaitsAgainWithItsOldAge"
   ]
  },
  {
   "id": "4.22d-keeps-dispatched_to",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkMisplaced.java",
     " dispatched_to = NULL,",
     ""
    ]
   ],
   "expect": [
    "aCheckWaitsAgainWithItsOldAge"
   ]
  },
  {
   "id": "4.22e-keeps-dispatched_partition",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkMisplaced.java",
     ", dispatched_partition = NULL\"",
     "\""
    ]
   ],
   "expect": [
    "aCheckWaitsAgainWithItsOldAge"
   ]
  },
  {
   "id": "4.22f-keeps-the-reason",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkMisplaced.java",
     "SET state = 'pending', reason = NULL, given_back_at",
     "SET state = 'pending', given_back_at"
    ]
   ],
   "expect": [
    "aCheckWaitsAgainWithItsOldAge"
   ]
  },
  {
   "id": "4.23-new-age",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkMisplaced.java",
     " expires_at = NULL,",
     " created_at = now(), expires_at = NULL,"
    ]
   ],
   "expect": [
    "aCheckWaitsAgainWithItsOldAge"
   ]
  },
  {
   "id": "4.24-any-status-goes-back",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/FactoryRunProjection.java",
     "failure_detail = ?, ended_at = now()\n                 WHERE run_id = ? AND status IN (?, ?)",
     "failure_detail = ?, ended_at = now()\n                 WHERE run_id = ?"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/FactoryRunProjection.java",
     "runId, FAILED, DISPATCH_FAILED, detail, runId, QUEUED, DISPATCH_UNCERTAIN)",
     "runId, FAILED, DISPATCH_FAILED, detail, runId)"
    ]
   ],
   "expect": [
    "aSecondMessageDoesNotTouchARunningBuild"
   ]
  },
  {
   "id": "4.25-another-cause",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/FactoryRunProjection.java",
     "runId, FAILED, DISPATCH_FAILED, detail, runId, QUEUED, DISPATCH_UNCERTAIN)",
     "runId, FAILED, \"RUNTIME_UNAVAILABLE\", detail, runId, QUEUED, DISPATCH_UNCERTAIN)"
    ]
   ],
   "expect": [
    "aBuildIsSentAgainWithTheSameRunId"
   ]
  },
  {
   "id": "4.26-only-queued",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/FactoryRunProjection.java",
     "runId, FAILED, DISPATCH_FAILED, detail, runId, QUEUED, DISPATCH_UNCERTAIN)",
     "runId, FAILED, DISPATCH_FAILED, detail, runId, QUEUED, QUEUED)"
    ]
   ],
   "expect": [
    "workWhoseSendIsNotAnsweredYetGoesBackToo"
   ]
  },
  {
   "id": "4.36-end-is-not-compared",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkMisplaced.java",
     "(CAST(? AS timestamptz) IS NULL OR expires_at = CAST(? AS timestamptz))",
     "(CAST(? AS timestamptz) IS NULL OR CAST(? AS timestamptz) IS NOT NULL)"
    ]
   ],
   "expect": [
    "aSecondMessageDoesNotTouchARunningCheck"
   ]
  },
  {
   "id": "4.37-no-end-is-refused",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkMisplaced.java",
     "CAST(? AS timestamptz) IS NULL OR",
     "CAST(? AS timestamptz) IS NOT NULL AND"
    ]
   ],
   "expect": [
    "anAnswerWithoutAnEndIsTaken"
   ]
  },
  {
   "id": "4.38-keeps-the-first-start",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkRunDispatcher.java",
     "SET started_at=now(),work_item_id",
     "SET work_item_id"
    ]
   ],
   "expect": [
    "theWaitIsNoTimeThatTheItemWorked"
   ]
  },
  {
   "id": "4.39-waiting-build-is-not-cancelled",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunResource.java",
     "if (!cancels.isSentAgain(runId)) {",
     "if (true) {"
    ]
   ],
   "expect": [
    "aBuildThatWaitsToBeSentAgainCanBeCancelled"
   ]
  },
  {
   "id": "4.40-waiting-build-is-steered",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkMisplacedIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunResource.java",
     "        requireLive(runId, \"steered\");\n",
     "        if (!cancels.isSentAgain(runId)) {\n            requireLive(runId, \"steered\");\n        }\n"
    ]
   ],
   "expect": [
    "aBuildThatWaitsToBeSentAgainCanBeCancelled"
   ]
  }
 ],
 "orch5": [
  {
   "id": "5.1-checks-do-not-end",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "        endChecks();\n",
     ""
    ]
   ],
   "expect": [
    "aCheckEndsAsCouldNotRunAfterTheLimit"
   ]
  },
  {
   "id": "5.2-builds-do-not-end",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "        each(over(), this::endBuild);\n",
     ""
    ]
   ],
   "expect": [
    "aRetryStartsFromTheBaseWithTheNoteAndTheOldBuildIsReleased",
    "aLaterStepAsksAPerson"
   ]
  },
  {
   "id": "5.3-owed-is-not-told",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "        each(owed(), this::askAPerson);\n",
     ""
    ]
   ],
   "expect": [
    "aStepWhoseItemWasNotToldIsToldByTheNextPass"
   ]
  },
  {
   "id": "5.4-step-starts-without-its-start",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "boolean needsItsStart = WorkStepAssembly.buildsStep(item) && item.steps().chainRun().isPresent();",
     "boolean needsItsStart = false;"
    ]
   ],
   "expect": [
    "aLaterStepAsksAPersonAndARetryWaitsForTheHostAgain"
   ]
  },
  {
   "id": "5.5-old-build-is-not-held",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "                    WorkRunHoldOutbox.holdRun(c, rs.getString(1));\n",
     ""
    ]
   ],
   "expect": [
    "aRetryStartsFromTheBase",
    "WorkHostWaitSingleBuildIT"
   ]
  },
  {
   "id": "5.6-clock-from-the-age",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "THEN now() END\"",
     "THEN created_at END\""
    ]
   ],
   "expect": [
    "aLongLineBeforeTheAbsenceDoesNotCount"
   ]
  },
  {
   "id": "5.7-clock-is-never-cleared",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "(waits_for_host_since IS NULL) = (attempt_id = ANY(?))",
     "waits_for_host_since IS NULL AND attempt_id = ANY(?)"
    ]
   ],
   "expect": [
    "aHostThatComesBackStartsTheClockAgain"
   ]
  },
  {
   "id": "5.8-given-back-is-not-counted",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "(found.usage().isGated() ? awayIn(found) : givenBackIn(c, table)).toArray()",
     "awayIn(found).toArray()"
    ]
   ],
   "expect": [
    "itEndsAfterTheLimitToo"
   ]
  },
  {
   "id": "5.9-setting-is-not-checked",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "if (limit.toSeconds() < 1 || limit.getNano() != 0) {",
     "if (false) {"
    ]
   ],
   "expect": [
    "WorkHostWaitSettingTest"
   ]
  },
  {
   "id": "5.10-away-with-no-worker",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactorySlots.java",
     "!workers.isEmpty() && readers(place)",
     "readers(place)"
    ]
   ],
   "expect": [
    "withNobodyWhoTakesBuildsNothingEnds"
   ]
  },
  {
   "id": "5.12-assembly-takes-a-held-build",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/WorkRunAssembly.java",
     "step==null && verifyHistory.canStartFrom(c,p)",
     "step==null && dev.codespire.orchestrator.work.WorkVerifyHistory.checkpointReadable(p.verification())"
    ]
   ],
   "expect": [
    "WorkHostWaitSingleBuildIT"
   ]
  },
  {
   "id": "5.13-check-goes-at-once",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueueRows.java",
     "e.state = 'pending' AND e.needs_slot AND (e.given_back_at IS NULL OR e.given_back_at <= now() - INTERVAL '1 minute'\n                   OR EXISTS (SELECT 1 FROM run_worker))",
     "e.state = 'pending' AND e.needs_slot"
    ]
   ],
   "expect": [
    "aCheckGoesAgainOnlyAfterAMinute"
   ]
  },
  {
   "id": "5.14-build-goes-at-once",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueueRows.java",
     "LEFT JOIN factory_run r ON r.run_id = e.start_run_id\n             WHERE e.state = 'pending' AND (e.given_back_at IS NULL OR e.given_back_at <= now() - INTERVAL '1 minute'\n                   OR EXISTS (SELECT 1 FROM run_worker))",
     "LEFT JOIN factory_run r ON r.run_id = e.start_run_id\n             WHERE e.state = 'pending'"
    ]
   ],
   "expect": [
    "aBuildGoesAgainOnlyAfterAMinute"
   ]
  },
  {
   "id": "5.15-old-wait-is-cleared",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkMisplaced.java",
     ", waits_for_host_since =\"\n            + \" CASE WHEN NOT EXISTS (SELECT 1 FROM run_worker) THEN waits_for_host_since END\"",
     ", waits_for_host_since = NULL\""
    ]
   ],
   "expect": [
    "itEndsAfterTheLimitToo"
   ]
  },
  {
   "id": "5.16-old-wait-always-stays",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkMisplaced.java",
     ", waits_for_host_since =\"\n            + \" CASE WHEN NOT EXISTS (SELECT 1 FROM run_worker) THEN waits_for_host_since END\"",
     "\""
    ]
   ],
   "expect": [
    "withAKnownWorkerTheOldWaitDoesNotCount"
   ]
  },
  {
   "id": "5.17-delivery-asks-no-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkDelivery.java",
     "(deliveryHosts.mustWait(id,effect.run()) || deliveryStores.mustWait(id,effect.run()))",
     "deliveryStores.mustWait(id,effect.run())"
    ]
   ],
   "expect": [
    "noPermitGoesToAHostThatIsAway"
   ]
  },
  {
   "id": "5.18-away-with-nobody-known",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkDeliveryHosts.java",
     "return isAnyKnown;",
     "return true;"
    ]
   ],
   "expect": [
    "withNoWorkerEverReportedItIsAsBefore"
   ]
  },
  {
   "id": "5.19a-stopped-worker-counts",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkDeliveryHosts.java",
     "NOT w.is_stopped AND ",
     ""
    ]
   ],
   "expect": [
    "aWorkerThatStoppedOrWentSilentIsAway"
   ]
  },
  {
   "id": "5.19b-silent-worker-counts",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkDeliveryHosts.java",
     "w.seen_at > now() - make_interval(secs => ?) AS",
     "make_interval(secs => ?) IS NOT NULL AS"
    ]
   ],
   "expect": [
    "aWorkerThatStoppedOrWentSilentIsAway"
   ]
  },
  {
   "id": "5.20-lane-off-is-away",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkDeliveryHosts.java",
     "AS is_at_work\"",
     "AND w.build_slots > 0 AS is_at_work\""
    ]
   ],
   "expect": [
    "aWorkerWithItsLaneOffStillDelivers"
   ]
  },
  {
   "id": "5.21a-wrong-host-is-away",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkDeliveryStores.java",
     "equals(unanswered.cause()) ? null : NOT_READY",
     "equals(unanswered.cause()) ? WorkDeliveryHosts.REASON : NOT_READY"
    ]
   ],
   "expect": [
    "aPermitThatTheWrongHostGaveBackNamesNoReason"
   ]
  },
  {
   "id": "5.21b-wrong-host-is-not-ready",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkDeliveryStores.java",
     "equals(unanswered.cause()) ? null : NOT_READY",
     "equals(unanswered.cause()) ? NOT_READY : NOT_READY"
    ]
   ],
   "expect": [
    "aPermitThatTheWrongHostGaveBackNamesNoReason"
   ]
  },
  {
   "id": "5.22-trigger-without-the-reason",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/resources/db/migration/V185__host_wait.sql",
     "OLD.reason IN ('build_store_unavailable', 'publisher_not_ready', 'build_host_away'",
     "OLD.reason IN ('build_store_unavailable', 'publisher_not_ready'"
    ],
    [
     "spire-orchestrator/src/main/resources/db/migration/V185__host_wait.sql",
     "NEW.reason IN ('build_store_unavailable', 'publisher_not_ready', 'build_host_away'",
     "NEW.reason IN ('build_store_unavailable', 'publisher_not_ready'"
    ]
   ],
   "expect": [
    "anOpenPageIsToldThatTheHostIsAway"
   ]
  },
  {
   "id": "5.23-page-does-not-say-it",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkItemSnapshot.java",
     "ps.setString(2, WorkDeliveryHosts.REASON);",
     "ps.setString(2, WorkDeliveryStores.NOT_READY);"
    ]
   ],
   "expect": [
    "noPermitGoesToAHostThatIsAway"
   ]
  },
  {
   "id": "5.24-goes-by-its-index",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueueView.java",
     "boolean goes = gone < usage.free() && goneTo.getOrDefault(row.place(), 0L) < usage.free(row.place());",
     "boolean goes = index < usage.free();"
    ]
   ],
   "expect": [
    "theLineShowsThatOnlyTheRowWithoutRoomWaits"
   ]
  },
  {
   "id": "5.25-goes-without-its-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueueView.java",
     " && goneTo.getOrDefault(row.place(), 0L) < usage.free(row.place())",
     ""
    ]
   ],
   "expect": [
    "theLineCountsTheRowsOfEachHost"
   ]
  },
  {
   "id": "5.26-line-never-says-away",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueueView.java",
     "return usage.isAway(place) ? HOST_AWAY : WAITING_FOR_SLOT;",
     "return WAITING_FOR_SLOT;"
    ]
   ],
   "expect": [
    "theLineSaysThatTheHostIsAwayAndNotFull"
   ]
  },
  {
   "id": "5.27-bell-without-the-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueueAttentionRows.java",
     "        hostAway(c, rows);\n",
     ""
    ]
   ],
   "expect": [
    "aCheckWaitsWhileItsHostIsAway",
    "aLaterStepAsksAPerson"
   ]
  },
  {
   "id": "5.33-any-state-is-sent-again",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunCancels.java",
     "' AND e.state = 'pending'\"",
     "'\""
    ]
   ],
   "expect": [
    "aBuildThatIsNotSentAgainCannotBeCancelled"
   ]
  },
  {
   "id": "5.35-pass-does-not-end-waits",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueue.java",
     "        hostWait.pass(found);\n",
     ""
    ]
   ],
   "expect": [
    "thePassStartsTheClockOfWorkWhoseHostIsAway"
   ]
  },
  {
   "id": "5.41-build-that-names-itself-goes-back",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkMisplaced.java",
     "!isAboutItself && ",
     ""
    ]
   ],
   "expect": [
    "aBuildThatNamesItselfDoesNotGoBack"
   ]
  },
  {
   "id": "5.42-never-ran-keeps-its-wait",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueueRows.java",
     "\",waits_for_host_since=NULL,given_back_at=NULL\"",
     "\"\""
    ]
   ],
   "expect": [
    "aBuildThatNeverRanStartsANewWait"
   ]
  },
  {
   "id": "5.43-run-does-not-say-why",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "        try (PreparedStatement ps = c.prepareStatement(\"UPDATE factory_run SET failure_detail = ?\"\n                + \" WHERE run_id = ? AND status = 'failed' AND failure_cause = 'DISPATCH_FAILED'\")) {\n            ps.setString(1, NOT_STARTED);\n            ps.setString(2, build.runId());\n            ps.executeUpdate();\n        }\n",
     ""
    ]
   ],
   "expect": [
    "aStepThatEndsAfterTheLimitSaysThatItWasNotStarted"
   ]
  },
  {
   "id": "5.44-verify-off-ends-nothing",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkHostWait.java",
     "        WorkItemTransitions.Outcome outcome = asked != null ? asked : transitions.complete(build.itemId(), nothingBought);\n",
     "        if (asked == null) {\n            return;\n        }\n        WorkItemTransitions.Outcome outcome = asked;\n"
    ]
   ],
   "expect": [
    "aLaterStepWithVerifySwitchedOffEndsItsItem"
   ]
  },
  {
   "id": "5.45-bell-without-the-delivery",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkAttentionRows.java",
     "deliveriesThatWait(c,rows,WorkDeliveryHosts.REASON,new",
     "if(false)deliveriesThatWait(c,rows,WorkDeliveryHosts.REASON,new"
    ]
   ],
   "expect": [
    "noPermitGoesToAHostThatIsAway"
   ]
  },
  {
   "id": "5.46-bell-without-builds",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryQueueHostsTest --tests *.FactoryTwoHostsIT --tests *.WorkDeliveryHostIT --tests *.WorkDeliveryWaitShownIT --tests *.WorkGivenBackAgainIT --tests *.WorkHostWaitIT --tests *.WorkHostWaitSettingTest --tests *.WorkHostWaitSingleBuildIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueueAttentionRows.java",
     "SELECT EXISTS (SELECT 1 FROM work_run_effect WHERE state = 'pending'\"\n            + \" AND waits_for_host_since IS NOT NULL) OR EXISTS (SELECT 1 FROM work_verify_effect",
     "SELECT EXISTS (SELECT 1 FROM work_verify_effect"
    ]
   ],
   "expect": [
    "aLaterStepAsksAPersonAndARetryWaitsForTheHostAgain"
   ]
  },
  {
   "id": "5.11-held-build-is-a-start",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkHostWaitIT --tests *.WorkHostWaitSingleBuildIT",
   "expect": [
    "WorkHostWaitIT.aRetryStartsFromTheBase",
    "WorkHostWaitSingleBuildIT."
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkVerifyHistory.java",
     "&& !WorkRunHoldOutbox.isHeld(c, previous.runId());",
     "&& (WorkRunHoldOutbox.isHeld(c, previous.runId()) || true);"
    ]
   ]
  }
 ],
 "scripts": [
  {
   "id": "5.34-host-wait-is-not-checked",
   "tests": "bash ./deploy/helm/spire/tests/render.sh --self-test",
   "edits": [
    [
     "deploy/helm/spire/templates/orchestrator.yaml",
     "{{- if not (regexMatch \"^[1-9][0-9]*[smh]$\" (toString $hostWait)) }}",
     "{{- if false }}"
    ]
   ],
   "expect": []
  },
  {
   "id": "5.47-reason-stays-run-failed",
   "tests": "set -o pipefail; cd spire-ui && NO_COLOR=1 npx vitest run src/components/work-items/DecisionPanel.test.tsx --reporter=verbose 2>&1 | sed -E 's/^ *✓/PASS/; s/^ *×/FAIL/'",
   "edits": [
    [
     "spire-ui/src/components/work-items/VerifyResult.tsx",
     "return newest?.reason === 'host_away' ? newest.reason : reason;",
     "return reason;"
    ]
   ],
   "expect": []
  },
  {
   "id": "5.48-oldest-build-says-it",
   "tests": "set -o pipefail; cd spire-ui && NO_COLOR=1 npx vitest run src/components/work-items/DecisionPanel.test.tsx --reporter=verbose 2>&1 | sed -E 's/^ *✓/PASS/; s/^ *×/FAIL/'",
   "edits": [
    [
     "spire-ui/src/components/work-items/VerifyResult.tsx",
     ".slice(-1)[0]",
     ".slice(0, 1)[0]"
    ]
   ],
   "expect": []
  },
  {
   "id": "6.1-worker-lacks-a-variable",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "has the variables of compose.ghcr.yml",
    "gives them the same values"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "      SPIRE_RUN_AGENT_MAX_TASKS: ${SPIRE_RUN_AGENT_MAX_TASKS:-512}\n",
     ""
    ]
   ]
  },
  {
   "id": "6.2-value-is-not-passed-on",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "gives them the same values (each.env)"
   ],
   "count": 1,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "${SPIRE_RUN_AGENT_CPU_MILLIS:-2000}",
     "2000"
    ]
   ]
  },
  {
   "id": "6.3-first-host-has-a-new-variable",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "has the variables of compose.ghcr.yml",
    "gives them the same values"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.ghcr.yml",
     "      SPIRE_OIDC_CLIENT_ID: spire-run-worker\n",
     "      SPIRE_OIDC_CLIENT_ID: spire-run-worker\n      SPIRE_TEST_NEW: TEST\n"
    ]
   ]
  },
  {
   "id": "6.4-waits-for-a-service",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "waits for no service of its own host"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "    restart: unless-stopped\n",
     "    restart: unless-stopped\n    depends_on: [postgres]\n"
    ]
   ]
  },
  {
   "id": "6.5-other-broker-port",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "its broker is the first host"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "KAFKA_BOOTSTRAP_SERVERS: ${SPIRE_SHARED_ADDRESS:?the private address of the first host}:34792",
     "KAFKA_BOOTSTRAP_SERVERS: ${SPIRE_SHARED_ADDRESS:?the private address of the first host}:9092"
    ]
   ]
  },
  {
   "id": "6.6-keycloak-name-leads-here",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "the name of the bundled Keycloak leads to the first host"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "\"host.docker.internal:${SPIRE_SHARED_ADDRESS:?the private address of the first host}\"",
     "\"host.docker.internal:host-gateway\""
    ]
   ]
  },
  {
   "id": "6.7-database-on-every-address",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "opens two more ports, on one address"
   ],
   "count": 2,
   "edits": [
    [
     "deploy/compose.shared.yml",
     "\"${SPIRE_SHARED_ADDRESS:?set in .env}:34732:5432\"",
     "\"34732:5432\""
    ]
   ]
  },
  {
   "id": "6.8-shared-address-has-a-default",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "starts without SPIRE_SHARED_ADDRESS"
   ],
   "count": 2,
   "edits": [
    [
     "deploy/compose.shared.yml",
     "SHARED://${SPIRE_SHARED_ADDRESS:?set in .env}",
     "SHARED://${SPIRE_SHARED_ADDRESS:-0.0.0.0}"
    ],
    [
     "deploy/compose.shared.yml",
     "\"${SPIRE_SHARED_ADDRESS:?set in .env}:34792:19092\"",
     "\"${SPIRE_SHARED_ADDRESS:-0.0.0.0}:34792:19092\""
    ],
    [
     "deploy/compose.shared.yml",
     "\"${SPIRE_SHARED_ADDRESS:?set in .env}:34732:5432\"",
     "\"${SPIRE_SHARED_ADDRESS:-0.0.0.0}:34732:5432\""
    ]
   ]
  },
  {
   "id": "6.9-other-broker-memory",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "changes only the listeners of the broker of compose.ghcr.yml"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.ghcr.yml",
     "--memory=1G",
     "--memory=2G"
    ]
   ]
  },
  {
   "id": "6.10-inner-listener-is-lost",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "and adds one"
   ],
   "count": 2,
   "edits": [
    [
     "deploy/compose.shared.yml",
     "INTERNAL://redpanda:9092,",
     ""
    ]
   ]
  },
  {
   "id": "6.11-first-host-alone-opens-the-database",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "compose.ghcr.yml alone opens the dashboard and Keycloak only"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.ghcr.yml",
     "    image: postgres:18.4-alpine\n",
     "    image: postgres:18.4-alpine\n    ports: [\"34732:5432\"]\n"
    ]
   ]
  },
  {
   "id": "6.12-partitions-have-a-default",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "starts without SPIRE_RUN_TOPIC_PARTITIONS"
   ],
   "count": 2,
   "edits": [
    [
     "deploy/compose.shared.yml",
     "${SPIRE_RUN_TOPIC_PARTITIONS:?set it in .env to at least the number of run workers}",
     "${SPIRE_RUN_TOPIC_PARTITIONS:-1}"
    ]
   ]
  },
  {
   "id": "6.13-version-has-a-default",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "starts without SPIRE_VERSION"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "${SPIRE_VERSION:?the same version as on the first host}",
     "${SPIRE_VERSION:-edge}"
    ]
   ]
  },
  {
   "id": "6.14-no-profile",
   "tests": ":spire-arch:test --rerun --tests *.DockerSocketMountsAreOptInTest --tests *.RunWorkerStopGraceTest --tests *.CredentialProxyDefaultTest",
   "expect": [
    "everyServiceMountingTheDockerSocketIsBehindAProfile",
    "theRunWorkerIsPresentInEachFileAndCarriesTheProfile"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "    profiles: [factory]\n",
     ""
    ]
   ]
  },
  {
   "id": "6.15-short-stop-arch",
   "tests": ":spire-arch:test --rerun --tests *.DockerSocketMountsAreOptInTest --tests *.RunWorkerStopGraceTest --tests *.CredentialProxyDefaultTest",
   "expect": [
    "theRunWorkerHasNinetySecondsToStopInEachFile"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "    stop_grace_period: 90s\n",
     "    stop_grace_period: 10s\n"
    ]
   ]
  },
  {
   "id": "6.15-short-stop-script",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "same stop_grace_period"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "    stop_grace_period: 90s\n",
     "    stop_grace_period: 10s\n"
    ]
   ]
  },
  {
   "id": "6.16-proxy-mode-arch",
   "tests": ":spire-arch:test --rerun --tests *.DockerSocketMountsAreOptInTest --tests *.RunWorkerStopGraceTest --tests *.CredentialProxyDefaultTest",
   "expect": [
    "everyShippedDefaultIsAll"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "${SPIRE_RUN_CREDENTIAL_PROXY_MODE:-ALL}",
     "${SPIRE_RUN_CREDENTIAL_PROXY_MODE:-REVIEWS}"
    ]
   ]
  },
  {
   "id": "6.16-proxy-mode-script",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "same values (default.env)"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "${SPIRE_RUN_CREDENTIAL_PROXY_MODE:-ALL}",
     "${SPIRE_RUN_CREDENTIAL_PROXY_MODE:-REVIEWS}"
    ]
   ]
  },
  {
   "id": "6.17-egress-mode-arch",
   "tests": ":spire-arch:test --rerun --tests *.DockerSocketMountsAreOptInTest --tests *.RunWorkerStopGraceTest --tests *.CredentialProxyDefaultTest",
   "expect": [
    "everyComposeFileForwardsTheEgressMode"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "${SPIRE_RUN_EGRESS_MODE:-report}",
     "${SPIRE_RUN_EGRESS_MODE:-off}"
    ]
   ]
  },
  {
   "id": "6.17-egress-mode-script",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "same values (default.env)"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "${SPIRE_RUN_EGRESS_MODE:-report}",
     "${SPIRE_RUN_EGRESS_MODE:-off}"
    ]
   ]
  },
  {
   "id": "6.18-shared-file-relaxes-the-guard",
   "tests": "bash ./deploy/helm/spire/tests/render.sh",
   "expect": [
    "compose.shared.yml mentions"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.shared.yml",
     "\n  postgres:\n",
     "\n  # SPIRE_SECURITY_ALLOW_INSECURE_PROVIDER_URLS\n  postgres:\n"
    ]
   ]
  },
  {
   "id": "6.19-publisher-edge",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "gives them the same values (default.env)"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "spire-publisher:${SPIRE_VERSION}}",
     "spire-publisher:edge}"
    ]
   ]
  },
  {
   "id": "6.20a-no-bridge",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "has the bridge spire-worker",
    "sets and removes the rule for"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "\nnetworks:\n  default:\n    driver_opts:\n      # The firewall rule of this host lets only this bridge reach the first host (the guide, step 2). With another name the\n      # run worker reaches nothing. Never put a container of a run on this network.\n      com.docker.network.bridge.name: spire-worker\n",
     ""
    ]
   ]
  },
  {
   "id": "6.20b-other-bridge",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "has the bridge spire-worker",
    "sets and removes the rule for"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "com.docker.network.bridge.name: spire-worker",
     "com.docker.network.bridge.name: spire-other"
    ]
   ]
  },
  {
   "id": "6.21-no-rule-on-the-first-host",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "sets and removes the rule for %i"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/README.md",
     "   PreUp = iptables -t raw -I PREROUTING ! -i %i -d 10.77.0.1 -p tcp -m multiport --dports 34792,34732 -j DROP\n",
     ""
    ]
   ]
  },
  {
   "id": "6.22-rule-stays-on-the-second-host",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "sets and removes the rule for spire-worker"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/README.md",
     "   PostDown = iptables -t raw -D PREROUTING ! -i spire-worker -d 10.77.0.1 -p tcp -m multiport --dports 34792,34732 -j DROP\n",
     ""
    ]
   ]
  },
  {
   "id": "6.23-rule-without-the-database",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "sets and removes the rule for spire-worker"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/README.md",
     "PreUp = iptables -t raw -I PREROUTING ! -i spire-worker -d 10.77.0.1 -p tcp -m multiport --dports 34792,34732 -j DROP",
     "PreUp = iptables -t raw -I PREROUTING ! -i spire-worker -d 10.77.0.1 -p tcp -m multiport --dports 34792 -j DROP"
    ]
   ]
  },
  {
   "id": "6.24a-shell-says-closed",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "the check of the guide gets its answer from the container"
   ],
   "count": 1,
   "edits": [
    [
     "deploy/README.md",
     "sudo docker run --rm alpine sh -c 'for port in 34767 34792 34732; do if nc -zw3 10.77.0.1 $port; then echo \"$port OPEN\"; else echo \"$port closed\"; fi; done'",
     "for port in 34767 34792 34732; do sudo docker run --rm alpine nc -zw3 10.77.0.1 $port && echo \"$port OPEN\" || echo \"$port closed\"; done"
    ]
   ]
  },
  {
   "id": "6.24b-no-port-that-must-be-open",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "the check of the guide gets its answer from the container"
   ],
   "count": 1,
   "edits": [
    [
     "deploy/README.md",
     "sudo docker run --rm alpine sh -c 'for port in 34767 34792 34732; do if nc -zw3 10.77.0.1 $port; then echo \"$port OPEN\"; else echo \"$port closed\"; fi; done'",
     "sudo docker run --rm alpine sh -c 'for port in 34792 34732; do if nc -zw3 10.77.0.1 $port; then echo \"$port OPEN\"; else echo \"$port closed\"; fi; done'"
    ]
   ]
  }
 ],
 "guide": [
  {
   "id": "6.25-end-without-the-search-path",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.aRunOfTheLostHostIsEndedOnce"
   ],
   "edits": [
    [
     "deploy/README.md",
     "     SET search_path TO orchestrator;\n",
     ""
    ]
   ]
  },
  {
   "id": "6.26-end-of-a-run-that-nobody-took",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.aRunThatNoWorkerTookIsNotEnded"
   ],
   "edits": [
    [
     "deploy/README.md",
     "\n         AND EXISTS (SELECT 1 FROM runworker.run_claim c WHERE c.run_id=factory_run.run_id AND c.slot='execute')",
     ""
    ]
   ]
  },
  {
   "id": "6.27a-list-without-the-claim-THE-LIST-SAYS-IT-SURVIVES",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.theListHasOnlyTheRunsOfAWorkerThatIsGone"
   ],
   "edits": [
    [
     "deploy/README.md",
     "       AND EXISTS (SELECT 1 FROM runworker.run_claim c WHERE c.run_id=r.run_id AND c.slot='execute')\n",
     ""
    ]
   ]
  },
  {
   "id": "6.27b-list-without-the-held-runs",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.theListHasOnlyTheRunsOfAWorkerThatIsGone"
   ],
   "edits": [
    [
     "deploy/README.md",
     "EXISTS (SELECT 1 FROM orchestrator.run_worker_hold h JOIN orchestrator.run_worker w USING (worker_id)\n                      WHERE h.hold_id=r.run_id AND h.is_held AND w.host='<lost>')\n         OR ",
     ""
    ]
   ]
  },
  {
   "id": "6.27c-list-with-every-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.theListHasOnlyTheRunsOfAWorkerThatIsGone"
   ],
   "edits": [
    [
     "deploy/README.md",
     "h.is_held AND w.host='<lost>'",
     "h.is_held"
    ]
   ]
  },
  {
   "id": "6.28-repair-of-every-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.theRepairTakesOnlyTheBuildsOfTheLostHost"
   ],
   "edits": [
    [
     "deploy/README.md",
     "release_pending=false WHERE held_on='<lost>' AND stored_at IS NULL",
     "release_pending=false WHERE stored_at IS NULL"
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
   "id": "6.30-new-block-that-nobody-runs",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.everyWritingBlockOfTheGuideIsRunHere"
   ],
   "edits": [
    [
     "deploy/README.md",
     "\n#### Back to one host\n",
     "\n#### Back to one host\n\n```sql\nUPDATE orchestrator.factory_run SET held_host=NULL WHERE false;\n```\n"
    ]
   ]
  },
  {
   "id": "6.31-hidden-items-without-the-search-path",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.theHiddenItemsAreShownAgain"
   ],
   "edits": [
    [
     "docs/HISTORY.md",
     "SET search_path TO orchestrator; UPDATE work_item SET left_out",
     "UPDATE work_item SET left_out"
    ]
   ]
  }
 ]
};

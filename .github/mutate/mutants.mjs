export const G={
 "fresh": [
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
  }
 ]
};

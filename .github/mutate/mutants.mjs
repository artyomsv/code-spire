export const G={
 "fresh": [
  {
   "id": "764.r3.9a-lease-is-not-given-away",
   "expect": [
    "NamedMeanwhileTest.aHostThatMayNotEndItLetsGoOfIt"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnseenPublication.java",
     "            worker.leases.disown(result.runId());\n",
     ""
    ]
   ],
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest"
  },
  {
   "id": "764.r3.9b-lease-keeps-its-owner",
   "expect": [
    "NamedMeanwhileTest.aHostThatMayNotEndItLetsGoOfIt"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkspaceLeases.java",
     ",owner_id='nobody'",
     ""
    ]
   ],
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest"
  },
  {
   "id": "764.r3.10-clock-of-the-worker",
   "expect": [
    "NamedMeanwhileTest.theEndReadsTheClockOfTheDatabase"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnseenPublication.java",
     "stale.orElseThrow()",
     "Instant.now().minusSeconds(worker.staleAfterSeconds)"
    ]
   ],
   "tests": ":spire-run-worker:test --rerun --tests *.OtherHostsPublicationTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.HeldPassWithoutUnitTest --tests *.HeldBuildReportTest --tests *.TwoHostsRowsTest --tests *.NamedMeanwhileTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest"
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
  }
 ]
};

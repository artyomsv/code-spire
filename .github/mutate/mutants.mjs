export const G={
 "java": [
  {
   "id": "pushing-run-without-the-registry",
   "tests": ":spire-run-worker:test --rerun --tests *.RunAckBudget*Test",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/LongestWork.java",
     "aroundTheUnit(LaneWork.PUSHING_RUN)",
     "budget.runtime.removalWindow(LaneWork.PUSHING_RUN)"
    ]
   ]
  },
  {
   "id": "topics-after-the-channels",
   "tests": ":spire-run-worker:test --rerun --tests *.RunTopics*Test --tests *.TopicPartitionsTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/RunTopics.java",
     "Interceptor.Priority.LIBRARY_BEFORE - 7",
     "Interceptor.Priority.LIBRARY_BEFORE + 7"
    ]
   ]
  },
  {
   "id": "status-after-the-last-one",
   "tests": ":spire-run-worker:test --rerun --tests *.WorkPartitionsTest --tests *.RunWorkerStatusReporterTest --tests *.BuildLaneStatusTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/RunWorkerStatusReporter.java",
     "isStarted && !isStopping && knowsItsPartitions()",
     "isStarted && knowsItsPartitions()"
    ]
   ]
  },
  {
   "id": "listener-is-not-named",
   "tests": ":spire-run-worker:test --rerun --tests *.WorkPartitionsInTheGroupTest --tests *.RaisedPartitionsTest --tests *.LeaveGroupTest",
   "edits": [
    [
     "spire-run-worker/src/main/resources/application.yml",
     "        consumer-rebalance-listener:\n          name: run-commands\n",
     ""
    ]
   ]
  },
  {
   "id": "new-partition-is-seen-late",
   "tests": ":spire-run-worker:test --rerun --tests *.WorkPartitionsInTheGroupTest --tests *.RaisedPartitionsTest --tests *.LeaveGroupTest",
   "edits": [
    [
     "spire-run-worker/src/main/resources/application.yml",
     "        # broker again, which is every 5 minutes by default.\n        metadata:\n          max:\n            age:\n              ms: 30000\n",
     "        # broker again, which is every 5 minutes by default.\n        metadata:\n          max:\n            age:\n              ms: 300000\n"
    ]
   ]
  },
  {
   "id": "emitter-ignores-the-partition",
   "tests": ":spire-orchestrator:test --rerun --tests *.FactoryPlacementIT --tests *.FactoryQueueManualRunIT --tests *.FactoryQueueKindsIT --tests *.RunLaunchTest --tests *.RunCommandEmitterTest --tests *.RunPlacementTest --tests *.WorkPrepareTransportTest --tests *.WorkVerifyTransportTest",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/RunCommandEmitter.java",
     "target.partition())",
     "null)"
    ]
   ]
  }
 ]
};

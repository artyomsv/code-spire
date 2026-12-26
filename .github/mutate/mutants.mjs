export const G={
 "fresh4": [
  {
   "id": "2.100-unsteady-worker-keeps-the-lease",
   "tests": ":spire-run-worker:test --tests *.TwoHostsGuestGuardsTest --tests *.LeaseHeartbeatLivenessTest",
   "expect": [
    "TwoHostsGuestGuardsTest.aWorkerThatJustCameBackLeavesAPublisherThatCanBeOnAnyHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnseenPublication.java",
     "            worker.leases.disown(result.runId()); // The lease goes back anyway. In this worker's name it would hold up its drain.\n            return;\n",
     "            return;\n"
    ]
   ]
  }
 ]
};

export const G={
 "fresh4": [
  {
   "id": "2.83-open-permit-counts-as-left",
   "tests": ":spire-run-worker:test --tests *.TwoHostsGiveBackTest",
   "expect": [
    "TwoHostsGiveBackTest.thePublisherOfAnOpenPermitIsNeverTakenAway"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/LeftPermits.java",
     " AND state='ready' AND permit_issued_at IS NOT NULL",
     " AND permit_issued_at IS NOT NULL"
    ]
   ]
  }
 ]
};

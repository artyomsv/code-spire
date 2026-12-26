export const G={
 "guide": [
  {
   "id": "6.27a-list-without-the-claim",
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
   "id": "6.32-list-with-a-run-that-goes-on",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.theListHasOnlyTheRunsOfAWorkerThatIsGone"
   ],
   "edits": [
    [
     "deploy/README.md",
     "       AND NOT EXISTS (SELECT 1 FROM runworker.run_lease l WHERE l.run_id=r.run_id AND l.preserved_at IS NULL AND l.heartbeat_at >= now() - interval '10 minutes')\n",
     ""
    ]
   ]
  },
  {
   "id": "6.33-list-without-a-kept-run",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.theListHasOnlyTheRunsOfAWorkerThatIsGone"
   ],
   "edits": [
    [
     "deploy/README.md",
     "l.preserved_at IS NULL AND ",
     ""
    ]
   ]
  }
 ]
};

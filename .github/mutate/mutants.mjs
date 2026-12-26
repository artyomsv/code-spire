export const G={
 "guide": [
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
  },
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
  }
 ]
};

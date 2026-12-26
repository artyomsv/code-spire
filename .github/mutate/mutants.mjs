const D='deploy/README.md',GT=':spire-orchestrator:test --rerun --tests *.GuideStatementsIT';
const r=(id,test,...edits)=>({id,tests:GT,expect:['GuideStatementsIT.'+test],edits});
const LIST='theListHasOnlyTheRunsOfAWorkerThatIsGone',SET='SET search_path TO orchestrator;';
const HOLD="EXISTS (SELECT 1 FROM orchestrator.run_worker_hold h JOIN orchestrator.run_worker w USING (worker_id)\n                      WHERE h.hold_id=r.run_id AND h.is_held AND w.host='<lost>')\n         OR ";
export const G={one:[
 r('27a-list-without-the-claim',LIST,[D,"       AND EXISTS (SELECT 1 FROM runworker.run_claim c WHERE c.run_id=r.run_id AND c.slot='execute')\n",'']),
 r('27b-list-without-the-held-runs',LIST,[D,HOLD,'']),
 r('27c-list-with-every-host',LIST,[D,"h.is_held AND w.host='<lost>'",'h.is_held']),
]};

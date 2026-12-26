const D='deploy/README.md',GT=':spire-orchestrator:test --rerun --tests *.GuideStatementsIT';
const r=(id,test,...edits)=>({id,tests:GT,expect:['GuideStatementsIT.'+test],edits});
const LIST='theListHasOnlyTheRunsOfAWorkerThatIsGone',SET='SET search_path TO orchestrator;';
const HOLD="EXISTS (SELECT 1 FROM orchestrator.run_worker_hold h JOIN orchestrator.run_worker w USING (worker_id)\n                      WHERE h.hold_id=r.run_id AND h.is_held AND w.host='<lost>')\n         OR ";
export const G={one:[
 r('25-end-without-the-search-path','aRunOfTheLostHostIsEndedOnce',[D,'     '+SET+'\n','']),
 r('26-end-of-a-run-that-nobody-took','aRunThatNoWorkerTookIsNotEnded',[D,"\n         AND EXISTS (SELECT 1 FROM runworker.run_claim c WHERE c.run_id=factory_run.run_id AND c.slot='execute')",'']),
 r('27a-list-without-the-claim-THE-LIST-SAYS-IT-SURVIVES',LIST,[D,"       AND EXISTS (SELECT 1 FROM runworker.run_claim c WHERE c.run_id=r.run_id AND c.slot='execute')\n",'']),
 r('27b-list-without-the-held-runs',LIST,[D,HOLD,'']),
 r('27c-list-with-every-host',LIST,[D,"h.is_held AND w.host='<lost>'",'h.is_held']),
 r('28-repair-of-every-host','theRepairTakesOnlyTheBuildsOfTheLostHost',[D,"release_pending=false WHERE held_on='<lost>' AND stored_at IS NULL",'release_pending=false WHERE stored_at IS NULL']),
 r('29-new-name-without-the-schema','aHostGetsItsNewName',[D,"UPDATE orchestrator.factory_run SET held_host='<new>'","UPDATE factory_run SET held_host='<new>'"]),
 r('30-new-block-that-nobody-runs','everyWritingBlockOfTheGuideIsRunHere',[D,'\n#### Back to one host\n','\n#### Back to one host\n\n'+'~~~sql\nUPDATE orchestrator.factory_run SET held_host=NULL WHERE false;\n~~~\n'.replaceAll('~','\x60')]),
 r('31-hidden-items-without-the-search-path','theHiddenItemsAreShownAgain',['docs/HISTORY.md',SET+' UPDATE work_item SET left_out','UPDATE work_item SET left_out']),
]};

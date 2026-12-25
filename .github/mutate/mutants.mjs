const O='spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/';
const at=t=>(id,...edits)=>({id,tests:':spire-orchestrator:test --rerun --tests *.'+t,edits});
const s=at('RunWorkersTest'),r=at('WorkReviewCheckReadLogTest');
const RW=O+'RunWorkers.java',CR=O+'CheckRead.java';
export const G={breaks:[
 s('5c-any-row-keeps-its-worker',[RW,'WHERE h.worker_id = w.worker_id AND " + IS_OPEN + ")")) {','WHERE h.worker_id = w.worker_id)")) {']),
 r('r1-logs-the-message',[CR,'ended.getClass().getName());','ended.getClass().getName() + ": " + ended.getMessage());']),
 r('r2-no-redirect-to-the-input',[CR,`        if (input != null && input.answer.state() != Future.State.SUCCESS) {
            input.tell(ended);
            return;
        }
`,'']),
 r('r3-no-isTold',[CR,'        if (isTold) return;\n','']),
]};

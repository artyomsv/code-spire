const W='spire-run-worker/src/main/java/dev/codespire/runworker/';
const near=':spire-run-worker:test --rerun '+['UnfinishedWorkTest','TwoWorkers*Test','WorkInHandTest','WorkerDrain*Test','Drain*Test','OrphanWatchdog*Test','WorkRunStoreTest','HeldBuildWithoutUnitTest','WorkRunWorker*Test'].map(x=>'--tests *.'+x).join(' ');
const b=(id,...edits)=>({id,tests:near,all:':spire-run-worker:test --rerun',edits});
const S=W+'WorkRunStore.java';
export const G={breaks:[
 b('a-no-send-before-the-publications',[W+'UnfinishedWork.java','            worker.answers.send(settled::contains); // Not every answer: a silent broker holds up each send.\n','']),
 b('b-one-limit-for-all',[S,`(SELECT * FROM runworker.work_run WHERE state='building' ORDER BY updated_at LIMIT 20) UNION ALL
                (SELECT * FROM runworker.work_run WHERE (state='publishing'`,`(SELECT * FROM runworker.work_run WHERE state='building' OR (state='publishing'`]),
 b('c-isGone-is-false',[W+'OrphanWatchdog.java','return runtime.discoverUnits().stream().noneMatch(listed -> listed.runId().equals(unit.runId()));','return false;']),
 b('d-during-ignores-isClosed',[W+'WorkInHand.java','if (isClosed) {','if (false) {']),
 b('e-handBack-does-nothing',[W+'WorkRunWorker.java','    void handBack(RunCommand.PublishWorkRun request) {\n','    void handBack(RunCommand.PublishWorkRun request) {\n        if(true)return;\n']),
 b('f-recovery-takes-a-fresh-lease',[S,'WHERE runworker.run_lease.preserved_at IS NOT NULL OR runworker.run_lease.heartbeat_at < ?\n','WHERE runworker.run_lease.preserved_at IS NOT NULL OR ?::timestamptz IS NOT NULL\n']),
]};

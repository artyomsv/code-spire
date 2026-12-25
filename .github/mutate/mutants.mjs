const W='spire-run-worker/src/main/java/dev/codespire/runworker/';
const near=':spire-run-worker:test --rerun '+['UnfinishedWorkTest','PermitHandBackTest','DeclinedPermit*Test','StoppingWorkerTest','TwoWorkers*Test','WorkInHandTest','WorkerDrain*Test','Drain*Test','OrphanWatchdog*Test','WorkRunStoreTest','HeldPublication*Test','HeldBuildWithoutUnitTest','WorkRunWorker*Test'].map(x=>'--tests *.'+x).join(' ');
const b=(id,...edits)=>({id,tests:near,all:':spire-run-worker:test --rerun',edits});
const R=W+'WorkRunWorker.java',P=W+'PermitHandBack.java',U=W+'UnfinishedWork.java',H=W+'HeldBuildRows.java';
const params='{stale, stale, asking.arm(), stale, stale, asking.arm(), stale, asking.leases.ownerId()}';
export const G={
first:[
 b('g-publish-does-not-ask-for-the-stop',[R,'        if(registry.isStopping()){handBack(request);return;}\n','']),
 b('h-no-stop-check-before-the-claim',[R,' || registry.isStopping())return false; // That may',')return false; // That may']),
 b('i-no-give-back-after-the-claim',[R,'        if(handBacks.gaveBack(request))return false; // The claim may have waited minutes for a check.\n','']),
 b('j-no-pause',[P,'boolean isInterrupted = isWaitInterrupted();','boolean isInterrupted = false;']),
 b('k-stop-does-not-wait',[R,'{handBacks.awaitAll(deadline);}','{}']),
 b('q-no-give-back-after-the-preparation',[R,'return !handBacks.isOpen(held) || !handBacks.gaveBack(request);','return true;']),
],
second:[
 b('l-observe-ignores-the-stop',[U,'if (worker.registry.isStopping()) {\n            return; // Asked','if (false) {\n            return; // Asked']),
 b('m-living-builds-are-listed',[H,`state='building' AND updated_at < ? AND
            """ + MAY_BE_ABANDONED + """
             ORDER BY`,`state='building'
             ORDER BY`],[H,params,'{asking.arm(), stale, asking.leases.ownerId()}']),
 b('n-living-publications-are-listed',[H,`held_by=? AND (
            """ + NO_LIVE_OWNER + """
                    OR EXISTS`,`held_by=? AND (
                    true OR EXISTS`],[H,params,'{stale, stale, asking.arm(), stale, stale, asking.arm(), asking.leases.ownerId()}']),
 b('o-own-lease-is-not-listed',[H,`                    OR EXISTS (SELECT 1 FROM runworker.run_lease l WHERE l.run_id=work_run.run_id AND l.owner_id=?)))
`,`                    ))
`],[H,params,'{stale, stale, asking.arm(), stale, stale, asking.arm(), stale}']),
 b('p-every-answer-is-sent',[U,'worker.answers.send(settled::contains);','worker.answers.send(id -> true);']),
 b('r-the-arm-was-asked-is-not-marked',[W+'HeldPublication.java','        worker.handBacks.ends(this); // From here on only the arm knows whether there is a publisher.\n','']),
 b('s-give-back-ignores-the-owner',[W+'DeclinedPermits.java','AND l.owner_id<>?)','AND ?::text IS NULL)']),
]};

const W='spire-run-worker/src/main/java/dev/codespire/runworker/';
const near=':spire-run-worker:test --rerun '+['UnfinishedWorkTest','Permit*Test','DeclinedPermit*Test','StoppingWorkerTest','TwoWorkers*Test','WorkInHandTest','WorkerDrain*Test','Drain*Test','WorkRunStoreTest','HeldPublication*Test','HeldBuildWithoutUnitTest','WorkRunWorker*Test'].map(x=>'--tests *.'+x).join(' ');
const b=(id,...edits)=>({id,tests:near,all:':spire-run-worker:test --rerun',edits});
const R=W+'WorkRunWorker.java',P=W+'PermitHandBack.java';
export const G={
first:[
 b('v1-begins-after-the-unit-lookup',[R,'        handBacks.begins(held); // Before the look at the stop, so one that comes later waits for this permit.\n',''],
  [R,'            Optional<RunHandle> unit=units().publishable(request.runId());\n            return unit.isPresent()','            Optional<RunHandle> unit=units().publishable(request.runId());\n            handBacks.begins(held);\n            return unit.isPresent()']),
 b('v2-answered-always-rethrows',[R,'if(!handBacks.mayGoBack(held))throw failure;\n            LOG.warnf(WithoutText.of(failure),"run %s: its publication failed','if(true)throw failure;\n            LOG.warnf(WithoutText.of(failure),"run %s: its publication failed']),
 b('v3-claimed-always-rethrows',[R,'if(!handBacks.mayGoBack(held))throw failure;\n            LOG.warnf(WithoutText.of(failure),"run %s: no publisher','if(true)throw failure;\n            LOG.warnf(WithoutText.of(failure),"run %s: no publisher']),
 b('v4-handBack-without-begins',[P,'        begins(permit);\n','']),
 b('v5-sends-after-ends',[P,'            LOG.infof("run %s: this worker is drained or stops;','            ends(permit);\n            LOG.infof("run %s: this worker is drained or stops;']),
 b('v6-waits-when-it-is-late',[P,'!isLate && isWaitInterrupted()','isWaitInterrupted()']),
],
second:[
 b('g-publish-does-not-ask-for-the-stop',[R,'            if(registry.isStopping())return false;\n','']),
 b('h-no-stop-check-before-the-claim',[R,' || registry.isStopping())return false; // That may',')return false; // That may']),
 b('i-no-give-back-after-the-claim',[R,'            if(handBacks.gaveBack(request))return false; // The claim may have waited minutes for a check.\n','']),
 b('j-no-pause',[P,'boolean isInterrupted = !isLate && isWaitInterrupted();','boolean isInterrupted = false;']),
 b('k-stop-does-not-wait',[R,'{handBacks.awaitAll(deadline);}','{}']),
 b('q-no-give-back-after-the-preparation',[R,'return !handBacks.mayGoBack(held) || !handBacks.gaveBack(request);','return true;']),
 b('r-the-arm-was-asked-is-not-marked',[W+'HeldPublication.java','        worker.handBacks.ends(this); // From here on only the arm knows whether there is a publisher.\n','']),
]};

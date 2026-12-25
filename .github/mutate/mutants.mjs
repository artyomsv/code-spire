const W='spire-run-worker/src/main/java/dev/codespire/runworker/';
const near=':spire-run-worker:test --rerun '+['Drain*Test','WorkerDrain*Test','Permit*Test','StopDuringRecoveryTest','RunRegistry*Test','UnfinishedWorkTest','Unsent*Test','TwoWorkers*Test','HeldPublication*Test','HeldBuildPublicationTest','DeclinedPermit*Test','StoppingWorkerTest','WorkRunWorkerTest'].map(x=>'--tests *.'+x).join(' ');
const b=(id,...edits)=>({id,tests:near,edits});
const D=W+'WorkerDrain.java',R=W+'RunRegistry.java',U=W+'UnfinishedWork.java',K=W+'WorkRunWorker.java',N=W+'UnsentRows.java';
const EARLY='if (worker.registry.isStopping() && !taken.isAsked()) {';
export const G={
one:[
 b('1-a-gone-caller-counts',[D,'answer == DrainRequests.Answer.WRITTEN','answer != DrainRequests.Answer.NOT_WRITTEN']),
 b('2-only-the-last-caller-counts',[D,'isTold |= answer','isTold = answer']),
 b('3-last-step-ignores-the-stop',[W+'HeldPublication.java','WorkerStopped.check(() -> !worker.registry.unlessStopping(this::asks));','worker.registry.unlessStopping(this::asks);']),
 b('4-stop-does-not-refuse-the-step',[R,'        if (stopping) {\n            return false;\n        }\n        step.run();','        if (false) {\n            return false;\n        }\n        step.run();']),
 b('5a-stop-is-not-synchronized',[R,'synchronized void stop() {','void stop() {']),
 b('5b-step-is-not-synchronized',[R,'synchronized boolean unlessStopping(','boolean unlessStopping(']),
 b('6-takeover-prepares-after-the-stop',[U,'claimPublicationRecovery(id, horizon) && !worker.registry.isStopping()','claimPublicationRecovery(id, horizon)']),
 b('7-takeover-keeps-its-lease',[U,EARLY,'if (false) {']),
 b('8-lease-goes-back-after-the-arm-was-asked',[U,EARLY,'if (worker.registry.isStopping()) {']),
],
two:[
 b('9-interrupt-is-not-cleared',[W+'PermitHandBack.java','boolean isInterrupted = Thread.interrupted();','boolean isInterrupted = Thread.currentThread().isInterrupted();']),
 b('10-lost-claim-is-not-given-back',[K,'            handBacks.gaveBack(request); // Also when only the answer of the claim was lost.\n','']),
 b('11-failed-claim-counts-as-claimed',[K,'return false; // A build that waits still is declined next','return true; // A build that waits still is declined next']),
 b('12a-named-runs-have-a-limit',[N,'" AND run_id = ANY(?) ORDER BY random()"','" AND run_id = ANY(?) ORDER BY random() LIMIT 20"']),
 b('12b-names-are-ignored',[N,'if (isOfAnyRun) {','if (true) {']),
 b('13a-warning-without-the-stack',[U,'LOG.warnf(WithoutText.of(failure), "run %s: retained','LOG.warnf("run %s: retained']),
 b('13b-warning-with-the-text',[U,'LOG.warnf(WithoutText.of(failure), "run %s: retained','LOG.warnf(failure, "run %s: retained']),
]};

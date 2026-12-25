const W='spire-run-worker/src/main/java/dev/codespire/runworker/';
const near=':spire-run-worker:test --rerun '+['Drain*Test','WorkerDrain*Test','Permit*Test','StopDuringRecoveryTest','RunRegistry*Test','UnfinishedWorkTest','Unsent*Test','TwoWorkers*Test','HeldPublication*Test','HeldBuildPublicationTest','DeclinedPermit*Test','StoppingWorkerTest','WorkRunWorkerTest','RefusedBeforeTheChannelsTest','OrphanWatchdog*Test'].map(x=>'--tests *.'+x).join(' ');
const b=(id,...edits)=>({id,tests:near,edits});
const D=W+'WorkerDrain.java',R=W+'RunRegistry.java',U=W+'UnfinishedWork.java',K=W+'WorkRunWorker.java',N=W+'UnsentRows.java';
const SH='deploy/run-worker/spire-drain.sh';
export const G={
one:[
 b('14-stop-does-not-wait-for-a-takeover',[U,'        worker.handBacks.begins(taken); // Before the look at the stop, so one that comes later waits.\n','']),
 b('15-stop-waits-for-the-publisher',[W+'HeldPublication.java','        isAsked = true;\n        worker.handBacks.ends(this);\n','        isAsked = true;\n']),
 b('16-takeover-claims-in-a-stop',[U,'if (!worker.registry.isStopping() && worker.store.claim','if (worker.store.claim']),
 b('17-takeover-keeps-its-lease-without-a-stop',[U,'if (!taken.isAsked()) {','if (worker.registry.isStopping() && !taken.isAsked()) {']),
 b('18-lost-claim-keeps-its-lease-without-a-stop',[K,'if(!held.isAsked())handBacks.letGo(request.runId());','']),
],
two:[
 b('19-lost-claim-goes-back-later',[K,'            return false;\n        }\n    }\n\n    /** The caller entered the run as active','            handBacks.gaveBack(request);\n            return false;\n        }\n    }\n\n    /** The caller entered the run as active']),
 b('20-build-sends-any-answers',[K,'        answers.sendOf(id); // By its name','        flushResults(); // By its name']),
 b('21-last-answer-is-not-heard',[SH,'        mv "$mine" "$over" 2>/dev/null && mine="$over"\n        end_with_the_answer\n','        mv "$mine" "$over" 2>/dev/null && mine="$over"\n']),
 b('22-end-without-the-rename',[SH,"trap 'mv \"$mine\" \"$over\" 2>/dev/null; rm -rf","trap 'rm -rf"]),
]};

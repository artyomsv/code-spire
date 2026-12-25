const W='spire-run-worker/src/main/java/dev/codespire/runworker/',D='spire-runtime-docker/src/main/java/dev/codespire/runtime/docker/',K='spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/';
const t=(m,...x)=>':'+m+':test --rerun '+x.map(y=>'--tests *.'+y).join(' ');
const RT=t('spire-run-worker','PermitDuringTheStopTest','StopDuringRecoveryTest','DrainScriptEndTest','DrainRequestRacesTest','LeaseHandBackTest');
const DT=t('spire-runtime-docker','DockerDiskPublicationIT','DockerStoredPublicationGuardsIT');
const KT=t('spire-runtime-k8s','HeldPublicationStartTest');
const b=(tests)=>(id,...edits)=>({id,tests,edits});
const r=b(RT),d=b(DT),k=b(KT);
const HP=W+'HeldPublication.java',HB=W+'PermitHandBack.java',SH='deploy/run-worker/spire-drain.sh';
const START='    /** The start is one step against the stop:';
export const G={one:[
 r('1-stop-before-the-arm-has-a-publisher',[HP,'WorkerStopped.check(worker.registry::isStopping);','WorkerStopped.check(() -> !worker.registry.unlessStopping(this::asks));']),
 r('2-start-is-no-step-against-the-stop',[HP,'() -> worker.registry.unlessStopping(this::asks)','() -> isAskedNow()'],[HP,START,'    private boolean isAskedNow() {\n        asks();\n        return true;\n    }\n\n'+START]),
 r('3-stop-waits-for-a-read-publisher',[HP,'A_PUBLISHER_ON_ITS_DISK, this::asks);','A_PUBLISHER_ON_ITS_DISK, () -> { });']),
 k('4-kubernetes-does-not-ask-last',[K+'HeldPublication.java','if (!call.start().marked().getAsBoolean()) {','if (false) {']),
 k('5-kubernetes-does-not-tell',[K+'HeldPublication.java','                start.found().run();\n','']),
 d('6-docker-disk-does-not-tell',[D+'DockerDiskPublication.java','            publish.start().found().run();\n','']),
 d('7-docker-store-does-not-tell',[D+'DockerStoredPublication.java','            asked.start().found().run();\n','']),
 r('8-worker-finds-the-ended-call',[SH,'over="$dir/.withdrawn-'+'$'+'{mine##*/}"','over="$mine.over"']),
 r('9-next-process-leaves-it',[W+'DrainRequests.java','"{" + PREFIX + "," + WITHDRAWN + "}*"','PREFIX + "*"']),
 r('10-interrupted-call-never-says-drained',[SH,'[ "$last" = drained ]','false']),
 r('11-any-answer-is-a-success',[SH,'[ "$last" = drained ]','[ -n "$last" ]']),
 r('12a-stop-does-not-try-a-lease-again',[HB,'(!open.isEmpty() || !areLeasesBack())','!open.isEmpty()']),
 r('12b-failed-lease-is-not-kept',[HB,'owed.add(runId)','true']),
 r('13-lease-of-a-publisher-at-work',[HB,'worker.registry.isExecuting(runId) || ','']),
 r('r1-15-stop-waits-for-the-publisher',[HP,'        isAsked = true;\n        worker.handBacks.ends(this);\n','        isAsked = true;\n']),
 r('r1-22-end-without-the-rename',[SH,'    mv "$mine" "$over" 2>/dev/null\n    last=','    last=']),
]};

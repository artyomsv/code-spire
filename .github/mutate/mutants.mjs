const W='spire-run-worker/src/main/java/dev/codespire/runworker/';
const RT=':spire-run-worker:test --rerun '+['PermitDuringTheStopTest','StopDuringRecoveryTest','DrainScriptEndTest','DrainRequestRacesTest','LeaseHandBackTest'].map(y=>'--tests *.'+y).join(' ');
const r=(id,...edits)=>({id,tests:RT,edits});
const HP=W+'HeldPublication.java',HB=W+'PermitHandBack.java',SH='deploy/run-worker/spire-drain.sh';
export const G={one:[
 r('1-stop-before-the-arm-has-a-publisher',[HP,'WorkerStopped.check(worker.registry::isStopping);','WorkerStopped.check(() -> !worker.registry.unlessStopping(this::asks));']),
 r('2-start-is-no-step-against-the-stop',[HP,'worker.registry.unlessStopping(this::asks)','asks()']),
 r('3-stop-waits-for-a-read-publisher',[HP,'A_PUBLISHER_ON_ITS_DISK, this::asks);','A_PUBLISHER_ON_ITS_DISK, () -> { });']),
 r('14-asks-before-the-mark-in-the-row',[HP,'worker.places.starts(held.permit()) && asks()','asks() && worker.places.starts(held.permit())']),
 r('15-mark-in-the-row-in-a-stop',[HP,'!worker.registry.isStopping() && ','']),
 r('16-failed-give-back-keeps-the-lease',[HB,'if (!isBack) {','if (false) {']),
 r('17-no-deadline-inside-the-pass',[HB,'if (!deadline.timeLeft().isPositive()) {','if (false) {']),
 r('r1-15-stop-waits-for-the-publisher',[HP,'        isAsked = true;\n        worker.handBacks.ends(this);\n','        isAsked = true;\n']),
],
two:[
 r('8-worker-finds-the-ended-call',[SH,'over="$dir/.withdrawn-'+'$'+'{mine##*/}"','over="$mine.over"']),
 r('9-next-process-leaves-it',[W+'DrainRequests.java','"{" + PREFIX + "," + WITHDRAWN + "}*"','PREFIX + "*"']),
 r('10-interrupted-call-never-says-drained',[SH,'[ "$last" = drained ]','false']),
 r('11-any-answer-is-a-success',[SH,'[ "$last" = drained ]','[ -n "$last" ]']),
 r('12a-stop-does-not-try-a-lease-again',[HB,'(!open.isEmpty() || !areLeasesBack(deadline))','!open.isEmpty()']),
 r('12b-failed-lease-is-not-kept',[HB,'owed.add(runId)','true']),
 r('13-lease-of-a-publisher-at-work',[HB,'worker.registry.isExecuting(runId) || ','']),
 r('18-signal-during-the-clean-up',[SH,'    code=$?\n    ignore_signals\n','    code=$?\n'],[SH,'|| return 0\n    ignore_signals\n','|| return 0\n']),
 r('r1-22-end-without-the-rename',[SH,'    mv "$mine" "$over" 2>/dev/null\n    last=','    last=']),
]};

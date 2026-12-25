const W='spire-run-worker/src/main/java/dev/codespire/runworker/';
const RT=':spire-run-worker:test --rerun '+['PermitDuringTheStopTest','StopDuringRecoveryTest','DrainScriptEndTest','DrainRequestRacesTest','LeaseHandBackTest'].map(y=>'--tests *.'+y).join(' ');
const r=(id,...edits)=>({id,tests:RT,edits});
const HP=W+'HeldPublication.java',HB=W+'PermitHandBack.java',SH='deploy/run-worker/spire-drain.sh';
export const G={one:[
 r('14-asks-before-the-mark-in-the-row',[HP,'worker.places.starts(held.permit()) && asks()','asks() && worker.places.starts(held.permit())']),
 r('15-mark-in-the-row-in-a-stop',[HP,'!worker.registry.isStopping() && ','']),
 r('16-failed-give-back-keeps-the-lease',[HB,'if (!isBack) {','if (false) {']),
 r('17-no-deadline-inside-the-pass',[HB,'if (!deadline.timeLeft().isPositive()) {','if (false) {']),
 r('18-signal-during-the-clean-up',[SH,'    code=$?\n    ignore_signals\n','    code=$?\n'],[SH,'|| return 0\n    ignore_signals\n','|| return 0\n']),
 r('2-start-is-no-step-against-the-stop',[HP,'worker.registry.unlessStopping(this::asks)','asks()']),
 r('12a-stop-does-not-try-a-lease-again',[HB,'(!open.isEmpty() || !areLeasesBack(deadline))','!open.isEmpty()']),
 r('13-lease-of-a-publisher-at-work',[HB,'worker.registry.isExecuting(runId) || ','']),
 r('r1-15-stop-waits-for-the-publisher',[HP,'        isAsked = true;\n        worker.handBacks.ends(this);\n','        isAsked = true;\n']),
]};

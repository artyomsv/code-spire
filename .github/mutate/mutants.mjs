const W='spire-run-worker/src/main/java/dev/codespire/runworker/',HP=W+'HeldPublication.java',HB=W+'PermitHandBack.java';
const RT=':spire-run-worker:test --rerun '+['MarkDuringTheStopTest','PermitDuringTheStopTest','StopDuringRecoveryTest','LeaseHandBackTest'].map(y=>'--tests *.'+y).join(' ');
const r=(id,expect,...edits)=>({id,tests:RT,expect,edits});
const LINE='worker.places.starts(held.permit(), () -> !worker.registry.isStopping()) && asks()',BACK='return areLeasesBack(deadline) && isNoneOpen;';
const LOCKED='MarkDuringTheStopTest.aStopWhileTheRowIsLockedGivesThePermitBack',BEFORE='PermitDuringTheStopTest.aStopBeforeTheMarkInTheRowGivesThePermitBack';
export const G={one:[
 r('r3-1-stop-is-looked-at-before-the-row',[LOCKED],[HP,LINE,'!worker.registry.isStopping() && worker.places.starts(held.permit(), () -> true) && asks()']),
 r('r3-2-mark-in-a-stop',[LOCKED,BEFORE],[HP,LINE,'worker.places.starts(held.permit(), () -> true) && asks()']),
 r('r3-3-mark-stays-when-the-answer-is-no',[LOCKED,BEFORE],[W+'PublicationPlaces.java','c -> isMarked(c, permit) && mayStart.getAsBoolean());','c -> isMarked(c, permit)) && mayStart.getAsBoolean();']),
 r('r3-4-permit-is-closed-before-the-commit',['MarkDuringTheStopTest.theStopWaitsForTheCommitOfTheMark','MarkDuringTheStopTest.aCommitOfTheMarkThatFailsInTheStopGivesThePermitBack'],[HP,LINE,'worker.places.starts(held.permit(), () -> worker.registry.unlessStopping(this::asks))']),
 r('r3-5-no-lease-while-a-permit-is-open',['LeaseHandBackTest.aStopTriesALeaseAlsoWhileAPermitIsOpen'],[HB,BACK,'return isNoneOpen && areLeasesBack(deadline);']),
 r('12a-stop-does-not-try-a-lease-again',['LeaseHandBackTest.aStopTriesAgainUntilTheLeaseIsBack'],[HB,BACK,'return isNoneOpen;']),
 r('14-asks-before-the-mark-in-the-row',['PermitDuringTheStopTest.aMarkThatFailsInTheStopGivesThePermitBack'],[HP,LINE,'asks() && worker.places.starts(held.permit(), () -> !worker.registry.isStopping())']),
 r('17-no-deadline-inside-the-pass',['LeaseHandBackTest.aStopWhoseTimeIsOverTriesNoLeaseMore'],[HB,'if (!deadline.timeLeft().isPositive()) {','if (false) {']),
]};

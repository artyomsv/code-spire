const HP='spire-run-worker/src/main/java/dev/codespire/runworker/HeldPublication.java';
const RT=':spire-run-worker:test --rerun '+['MarkDuringTheStopTest','PermitDuringTheStopTest','StopDuringRecoveryTest'].map(y=>'--tests *.'+y).join(' ');
const r=(id,expect,...edits)=>({id,tests:RT,expect,edits});
const M='MarkDuringTheStopTest.',P='PermitDuringTheStopTest.',COMMIT=M+'theStopWaitsForTheCommitOfTheMarkAndNothingIsStartedAfterIt';
const LOOK='worker.places.starts(held.permit(), () -> !worker.registry.isStopping())',ASKS='    private void asks() {\n';
export const G={one:[
 r('r3-1-mark-stays-in-a-stop',[M+'aStopWhileTheRowIsLockedGivesThePermitBack',P+'aStopBeforeTheMarkInTheRowGivesThePermitBack'],[HP,LOOK,'worker.places.starts(held.permit(), () -> true)']),
 r('r3-2-no-last-look-after-the-commit',[COMMIT,P+'aStopJustBeforeTheArmIsAskedStillGivesThePermitBack','StopDuringRecoveryTest.aStopJustBeforeTheArmIsAskedGivesItsLeaseBack'],[HP,'&& worker.registry.unlessStopping(this::asks),','&& asksAnyway(),'],[HP,ASKS,'    private boolean asksAnyway() {\n        asks();\n        return true;\n    }\n\n'+ASKS]),
 r('r3-4-permit-is-closed-before-the-commit',[COMMIT,M+'aCommitOfTheMarkThatFailsInTheStopGivesThePermitBack'],[HP,LOOK,'worker.places.starts(held.permit(), () -> worker.registry.unlessStopping(this::asks))']),
 r('14-asks-before-the-mark-in-the-row',[P+'aMarkThatFailsInTheStopGivesThePermitBack'],[HP,'() -> (publication.unitOutlivesItsWork() ||','() -> worker.registry.unlessStopping(this::asks) && (publication.unitOutlivesItsWork() ||']),
]};

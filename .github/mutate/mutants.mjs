const W='spire-run-worker/src/main/java/dev/codespire/runworker/',WW=W+'WorkRunWorker.java',PT=W+'PermitTries.java';
const RT=':spire-run-worker:test --rerun --tests *.PermitTriesTest --tests *.PermitSiblingTimeTest';
const r=(id,expect,...edits)=>({id,tests:RT,expect:expect.map(x=>x.includes('.')?x:'PermitTriesTest.'+x),edits});
const S='PermitSiblingTimeTest.',ENDS=['aLivingWorkerTriesUntilThePermitEnds','aDrainedWorkerTriesUntilThePermitEnds'];
// The tries of break 4 end after 5 minutes with the same answer, so only a time limit shows them.
const LIMIT=['spire-run-worker/src/test/java/dev/codespire/runworker/PermitTriesTest.java','@QuarkusTest\nclass PermitTriesTest','@QuarkusTest\n@org.junit.jupiter.api.Timeout(30)\nclass PermitTriesTest'];
const REPEAT='()->!held.isAsked()',FIRST='int doubled = worker.registry.isStopping() ? 0 : ',LATER='left = worker.registry.isStopping() ? Duration.ZERO : ';
export const G={one:[
 r('1-living-worker-tries-once',['aLivingWorkerPublishesAfterAListThatFailed','aClaimThatFailedIsMadeAgain','aStopBetweenTwoTriesGivesThePermitBack'],[WW,REPEAT,'()->false']),
 r('2-again-after-a-publisher-was-asked-for',['nothingIsTriedAgainOnceAPublisherWasAskedFor'],[WW,REPEAT,'()->true']),
 r('3-give-back-is-tried-once',['aDrainedWorkerGivesThePermitBackAfterAListThatFailed','aStoppingWorkerGivesThePermitBackAfterAListThatFailed','aDeclineThatFailedIsMadeAgainWithNoSecondWaitForTheSibling','aDrainedWorkerTriesUntilThePermitEnds'],[W+'PermitHandBack.java','isDeclined(request, tries), () -> true)','isDeclined(request, tries), () -> false)']),
 r('4-control-must-survive-time-limit-alone',[],LIMIT),
 r('4-tries-do-not-end-with-the-permit',ENDS,[PT,'endsAt = expires.isBefore(limit) ? expires : limit;','endsAt = limit;'],LIMIT),
 r('5-tries-do-not-end-with-the-stop',['aStopWhoseTimeIsOverMakesNoSecondTry'],[PT,'\n                && (!worker.registry.isStopping() || worker.deadline.timeLeft().isPositive())','']),
 r('6-sibling-is-waited-for-again',['aDeclineThatFailedIsMadeAgainWithNoSecondWaitForTheSibling'],[PT,'        isSiblingWaitedFor = true;\n','']),
 r('7-interrupt-gives-no-more-try',['anInterruptBetweenTwoTriesStillGivesThePermitBack'],[PT,'return true; // One more','return false; // One more']),
 r('8-log-has-the-text-of-the-fault',ENDS,[PT,'LOG.errorf(WithoutText.of(failure), ','LOG.errorf(failure, ']),
 r('9-run-stays-active-between-two-tries',['theRunIsNotActiveBetweenTwoTries'],[WW,'            active.leave(request.runId());\n','']),
 r('10-wait-does-not-double',[S+'theWaitDoublesWithEachPermitThatCameBack',S+'theWaitIsAtMostHalfOfWhatIsLeftOfThePermit'],[PT,'multipliedBy(1L << doubled)','multipliedBy(1L)']),
 r('11-wait-has-no-bound',[S+'theWaitIsAtMostHalfOfWhatIsLeftOfThePermit'],[PT,'.dividedBy(2)','.dividedBy(1)']),
 r('12-stop-has-more-than-the-first-wait',[S+'aStoppingWorkerHasNoTimeForMoreThanTheFirstWait'],[PT,FIRST,'int doubled = '],[PT,LATER,'left = ']),
 r('13-stop-does-not-end-a-long-wait',[S+'aStopEndsALongWait'],[PT,LATER,'left = ']),
 r('14-silent-store-counts-too',[S+'aPermitThatCameBackForASilentStoreChangesNothing'],[W+'DeclinedRows.java','AND cause=?)','AND (cause=? OR cause IS NULL))']),
]};

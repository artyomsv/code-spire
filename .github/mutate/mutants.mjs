const W='spire-run-worker/src/main/java/dev/codespire/runworker/';
const T=':spire-run-worker:test --rerun --tests *.RunAckBudget*Test --tests *.DrainTimeTest --tests *.PostedReportsTest';
const w=(id,...e)=>({id,tests:T,edits:[e]});
const L=W+'LongestWork.java',K=W+'RunLeaseKeeper.java',H=W+'HeldBuildObserver.java',R='spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/RemovalTimes.java';
const D='UnitTeardown.DROP_FETCH_SECRET',Y='UnitTeardown.DESTROY_WAIT',P='UnitTeardown.PARK_WAIT';
export const G={java:[
 w('draft-has-no-removal',L,'.plus(budget.runtime.removalWindow(LaneWork.DRAFT))',''),
 w('pushing-run-has-no-removal',L,'.plus(budget.runtime.removalWindow(LaneWork.PUSHING_RUN))',''),
 w('held-build-has-no-removal',L,'.plus(budget.runtime.removalWindow(LaneWork.HELD_BUILD))',''),
 w('held-build-has-no-store-questions',L,'.plus(StoredBuilds.QUESTIONS_OF_A_BUILD)',''),
 w('read-only-run-has-no-observation',L,'OBSERVATIONS + RESULTS_OF_A_READ_ONLY_RUN','RESULTS_OF_A_READ_ONLY_RUN'),
 w('pushing-run-has-no-observation',L,'OBSERVATIONS + RESULTS_OF_A_PUSHING_RUN','RESULTS_OF_A_PUSHING_RUN'),
 w('held-build-has-no-observation',L,'.plus(brokerWait.multipliedBy(OBSERVATIONS));',';'),
 w('k8s-draft-removal-is-zero',R,'DRAFT -> '+Y,'DRAFT -> Duration.ZERO'),
 w('k8s-pushing-run-without-the-secret',R,D+'.plus('+Y+')',Y),
 w('k8s-pushing-run-without-the-destroy',R,D+'.plus('+Y+')',D),
 w('k8s-held-build-without-the-secret',R,D+'.plus('+P+')',P),
 w('k8s-held-build-without-the-park',R,D+'.plus('+P+')',D),
 w('keeper-posts-the-limits',K,'results.emit(observed);','results.post(observed);'),
 w('held-build-posts-the-limits',H,'worker.results.report(observed);','worker.results.post(observed);'),
 w('held-build-waits-with-the-start',H,'worker.results.post(new RunResult.RunStarted(','worker.results.report(new RunResult.RunStarted('),
 w('chart-drain-is-5867','deploy/helm/spire/values.yaml','  drainSeconds: 6000\n','  drainSeconds: 5867\n'),
]};

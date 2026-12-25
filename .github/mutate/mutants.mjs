const W='spire-run-worker/src/main/java/dev/codespire/runworker/';
const M=':spire-run-worker:test ',T=M+'--tests *.RunAckBudget*Test --tests *.DrainTimeTest --tests *.PostedReportsTest',O=M+'--tests *.PostedReportsTest --tests *.HeldBuild*Test --tests *.WorkRun*Test --tests *.UnsentOrderTest';
const at=tests=>(id,...edits)=>({id,tests,edits}),w=at(T),o=at(O);
const S=W+'SignInSession.java',L=W+'LongestWork.java',K=W+'RunLeaseKeeper.java',H=W+'HeldBuildObserver.java';
export const G={
java:[
 w('sign-in-has-no-broker-wait',[S,'.plus(brokerWait.multipliedBy(REPORTS))','']),
 w('sign-in-has-two-broker-waits',[S,'REPORTS = 3;','REPORTS = 2;']),
 w('sign-in-has-no-end-window',[S,'.plus(runtime.endWindow())','']),
 w('sign-in-gets-a-zero-broker-wait',[L,'SignInSession.longest(budget.signIns, brokerWait)','SignInSession.longest(budget.signIns, Duration.ZERO)']),
 w('read-only-run-has-no-broker-wait',[L,'each.add(readOnlyRun().plus(brokerWait));','each.add(readOnlyRun());']),
 w('pushing-run-has-no-broker-wait',[L,'.plus(brokerWait.multipliedBy(RESULTS_OF_A_PUSHING_RUN))','']),
 w('keeper-waits-with-the-start',[K,'results.post(new RunResult.RunStarted(','results.emit(new RunResult.RunStarted(']),
 w('keeper-waits-with-the-limits',[K,'results.post(observed);','results.emit(observed);']),
 o('held-build-waits-with-the-limits',[H,'worker.results.post(observed);','worker.results.report(observed);']),
 o('held-build-waits-with-the-start',[H,'worker.results.post(new RunResult.RunStarted(','worker.results.report(new RunResult.RunStarted(']),
]};

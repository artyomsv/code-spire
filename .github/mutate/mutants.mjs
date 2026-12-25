const W='spire-run-worker/src/main/java/dev/codespire/runworker/',H=W+'HarnessSignInWorker.java',Y='spire-run-worker/src/main/resources/application.yml';
const T=':spire-run-worker:test '+['*SignIn*Test','*.StopDeadlineTest','*.ShutdownBudgetTest','*.FinishedReviewAtStopTest','*.ReadOnlyRunShutdownTest','*.StoppedRunFactsTest','*.ProducerCloseShippedTest'].map(t=>'--tests '+t).join(' ');
const w=(id,...edits)=>({id,tests:T,edits});
const SEND='return parts.results().send(new HarnessSignInResult.Failed(signInId,\n                HarnessSignInResult.Failed.WORKER_STOPPED, STOPPED_DETAIL));';
export const G={worker:[
 w('each-part-starts-the-clock-again',[W+'StopDeadline.java','if (endsAt == null) {','if (budget != null) {']),
 w('sign-ins-start-no-clock',[H,'        deadline.begin();\n        units.stopAll();','        units.stopAll();']),
 w('sign-ins-stop-after-the-reviews',[H,'stop(@Observes @Priority(Interceptor.Priority.APPLICATION + 400)','stop(@Observes @Priority(Interceptor.Priority.APPLICATION + 550)']),
 w('each-report-waits-alone',[H,'signInResults().await(id, sent, deadline.timeLeft())','signInResults().await(id, sent)']),
 w('stop-reports-are-not-waited-for',[H,'        stopReports.forEach((id, sent) -> signInResults().await(id, sent, deadline.timeLeft()));\n','']),
 w('wait-comes-before-the-reviews',[H,'awaitStopReports(@Observes @Priority(Interceptor.Priority.APPLICATION + 600)','awaitStopReports(@Observes @Priority(Interceptor.Priority.APPLICATION + 450)']),
 w('stop-waits-for-each-report',[W+'SignInSession.java',SEND,SEND.replace('return parts.results().send(','return CompletableFuture.completedFuture(parts.results().deliver(').replace('STOPPED_DETAIL));','STOPPED_DETAIL)));')]),
 w('producers-close-for-ten-seconds',[Y,'        close-timeout: 2000\n','']),
 w('run-results-close-for-two-seconds',[Y,'        close-timeout: 10000\n','']),
]};

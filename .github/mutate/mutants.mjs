const W='spire-run-worker/src/main/java/dev/codespire/runworker/',C='deploy/helm/spire/templates/run-worker.yaml';
const T=':spire-run-worker:test --tests *.StopAdmissionTest --tests *.RefusedBeforeTheChannelsTest --tests *.HeartbeatLiveness*Test --tests *.RunAckBudget*Test --tests *.DrainTimeTest --tests *.SignInStopWaitTest --tests *.ReadOnlyRunShutdownTest --tests *.ShutdownBudgetTest';
const w=(id,...edits)=>({id,tests:T,edits}),c=(id,...edits)=>({id,tests:'',edits});
const R=W+'ReadOnlyRunShutdown.java',H=W+'HeartbeatLiveness.java';
const NO='void takeNoMore(@Observes @Priority(RunWorkerStatusReporter.BEFORE_THE_RUNS_END - 1) ShutdownEvent event) {\n        registry.stop();\n';
const CHECK='void check(@Observes @Priority(WorkerDrain.BEFORE_THE_CHANNELS) StartupEvent event) {',PLAIN='void check(@Observes StartupEvent event) {';
const VERIFY='        verify(new Timings(limit, heartbeatEvery, shutdownBudget), Duration.ofSeconds(staleAfterSeconds));\n';
export const G={
java:[
 w('take-no-more-is-empty',[R,NO,NO.replace('        registry.stop();\n','')]),
 w('take-no-more-is-later',[R,'BEFORE_THE_RUNS_END - 1)','BEFORE_THE_RUNS_END + 450)']),
 w('heartbeat-check-has-no-priority',[H,CHECK,PLAIN]),
 w('shutdown-check-has-no-priority',[R,CHECK,PLAIN]),
 w('clock-starts-in-the-check',[H,VERIFY,VERIFY+'        lastWritten.compareAndSet(null, clock.instant());\n']),
 w('sign-in-is-not-in-the-longest-run',[W+'RunAckBudget.java','longer(reviewBudget().whole(), SignInSession.LONGEST)','reviewBudget().whole()']),
 w('drain-is-not-rounded-up',[W+'DrainTime.java','longestRun.plusSeconds(1).minusNanos(1).toSeconds()','longestRun.toSeconds()']),
 w('stop-reports-get-the-whole-budget',[W+'HarnessSignInWorker.java','await(id, sent, deadline.timeLeft())','await(id, sent, deadline.budget())']),
],
chart:[
 c('refused-drain-is-printed',[C,'{{- fail "runWorker.drainSeconds must be a whole number of seconds from 0 to 99999. Set it to 0 for a deploy that does not wait for running work." -}}','{{- fail (printf "runWorker.drainSeconds must be a whole number of seconds from 0 to 99999, not %s" $seconds) -}}']),
]};

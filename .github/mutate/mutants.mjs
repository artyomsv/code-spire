const W='spire-run-worker/src/main/java/dev/codespire/runworker/',C='deploy/helm/spire/',Y=C+'templates/run-worker.yaml',Q=C+'templates/_run-quota.tpl';
const T=':spire-run-worker:test --tests *.StopTimeTest';
const w=(id,...edits)=>({id,tests:T,edits}),c=(id,...edits)=>({id,tests:'',edits});
const P='@Observes @Priority(WorkerDrain.BEFORE_THE_CHANNELS) StartupEvent event',N='@Observes StartupEvent event';
export const G={
worker:[
 w('start-forgets-the-drain-answer',[W+'StopTime.java','verify(budget, drainAnswer(drainSeconds), List.of(','verify(budget, drainAnswer(0), List.of(']),
],
chart:[
 c('drain-of-four-digits-at-most',[Y,'[0-9]{0,4})$"','[0-9]{0,3})$"']),
]};

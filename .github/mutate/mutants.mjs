const W='spire-run-worker/src/main/java/dev/codespire/runworker/',C='deploy/helm/spire/templates/run-worker.yaml';
const WT=':spire-run-worker:test --tests *.StopTimeTest --tests *.HeartbeatLiveness*Test',AT=':spire-arch:test --rerun --tests *.RunWorkerStopGraceTest';
const at=tests=>(id,...edits)=>({id,tests,edits}),w=at(WT),a=at(AT),c=at('');
const grace=f=>[f,'stop_grace_period: 90s','stop_grace_period: 60s'];
export const G={
java:[
 w('closes-are-not-counted',[W+'StopTime.java','.plus(drainAnswer)\n                .plus(CLOSES);','.plus(drainAnswer);']),
 w('stop-grace-is-60',[W+'HeartbeatLiveness.java','STOP_GRACE = Duration.ofSeconds(90);','STOP_GRACE = Duration.ofSeconds(60);']),
 a('compose-gives-60',grace('deploy/compose.yml')),
 a('compose-ghcr-gives-60',grace('deploy/compose.ghcr.yml')),
],
chart:[
 c('pod-has-60-after-the-drain',[C,'add $drain 90 }}','add $drain 60 }}']),
 c('liveness-restart-has-60',[C,'as long as a deploy.\n            terminationGracePeriodSeconds: 90\n','as long as a deploy.\n            terminationGracePeriodSeconds: 60\n']),
 c('startup-restart-has-60',[C,'10 }}\n            {{- if $drain }}\n            terminationGracePeriodSeconds: 90\n','10 }}\n            {{- if $drain }}\n            terminationGracePeriodSeconds: 60\n']),
]};

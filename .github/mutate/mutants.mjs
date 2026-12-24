const K='spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/',P=K+'LatePolicy.java',HP=K+'HeldPublication.java',PS=K+'PublishStep.java';
const ALL=':spire-runtime-k8s:test --tests *Test',ONE=':spire-runtime-k8s:test --tests *.LatePolicyTest';
const m=(id,tests,...edits)=>({id,tests,edits});
const END='                        + " finalizer on it", name, renewWait);\n                return;\n';
// The wait that never ends would hang the job, so that one break gets a limit for each test.
const LIMIT=['spire-runtime-k8s/build.gradle.kts','    systemProperty("junit.jupiter.execution.parallel.enabled", "true")\n','    systemProperty("junit.jupiter.execution.parallel.enabled", "true")\n    systemProperty("junit.jupiter.execution.timeout.default", "60 s")\n'];
export const G={
policy:[
 m('late-old-policy-fails',ALL,[P,END,END.replace('return;','throw new RuntimeCallFailedException("the old network policy stayed");')]),
 m('wait-never-ends',ONE,[P,'if (System.nanoTime() > deadline) {','if (deadline == 0 && System.nanoTime() > deadline) {'],LIMIT),
 m('old-policy-is-not-deleted',ALL,[P,'        policies().withName(name).delete();\n','']),
 m('gate-renews',ALL,[P,'if (taken.isEmpty() || kind == LatePublisher.GATE) {','if (taken.isEmpty()) {']),
 m('push-uses-an-old-policy',ALL,[P,'            throw taken.orElseThrow();\n','            return;\n']),
 m('push-renews',ALL,[P,'if (kind == LatePublisher.PUSH) {','if (kind == LatePublisher.PUSH && taken.isEmpty()) {']),
],
mark:[
 m('every-refusal-is-waited-for',ALL,[P,'if (refused.getCode() != HttpURLConnection.HTTP_CONFLICT) {','if (refused.getCode() == HttpURLConnection.HTTP_OK) {']),
 m('network-after-the-mark',ALL,[HP,'refusedBeforeTheMark(runId, call).or(() -> withoutNetwork(unit));','refusedBeforeTheMark(runId, call);'],
  [HP,'            anchors.markPermit(runId, permit.id());\n','            anchors.markPermit(runId, permit.id());\n            Optional<Finalization> shut = withoutNetwork(unit);\n            if (shut.isPresent()) {\n                return shut;\n            }\n']),
 m('interrupt-is-swallowed',ALL,[P,'            Thread.currentThread().interrupt();\n            throw new RuntimeCallFailedException("interrupted while the old network policy " + name + " was removed");\n','            LOG.debug("interrupted at {}", name);\n']),
 m('interrupt-flag-is-lost',ALL,[P,'            Thread.currentThread().interrupt();\n','']),
 m('push-and-gate-get-no-policy',ALL,[PS,'            pods.openNetwork(late.unit(), target.kind());\n','']),
],
};
const keep=['interrupt-flag-is-lost','push-and-gate-get-no-policy'];const two=[...G.policy,...G.mark].filter(x=>keep.includes(x.id));delete G.policy;delete G.mark;G.two=two;

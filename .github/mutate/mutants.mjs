const P='spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/LatePolicy.java';
const V='spire-orchestrator/src/main/resources/db/migration/V182__work_delivery_wait_notice.sql',W='spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkItemSnapshot.java';
const K8S=':spire-runtime-k8s:test --tests *.LatePolicyTest --tests *.PermitNetworkTest',STORE=':spire-orchestrator:test --tests *.WorkBuildStoreIT --tests *.WorkDeliveryWaitShownIT';
const k=(id,...edits)=>({id,tests:K8S,edits}),s=(id,...edits)=>({id,tests:STORE,edits});
const WHY='(isOldSeen ? notReplaced(name) + "; the last answer: " : "") + failed.getMessage()';
const HELD="AND d.reason = ?\n                AND EXISTS (SELECT 1 FROM factory_run r WHERE r.run_id = d.run_id AND r.held_store_id IS NOT NULL))\n";
const INDEX="(run_id, generation) WHERE state IN ('pending', 'publishing');";
export const G={
policy:[
 k('reason-always-names-the-finalizer',[P,WHY,'notReplaced(name) + "; the last answer: " + failed.getMessage()']),
 k('answer-is-dropped-after-an-old-policy',[P,WHY,'isOldSeen ? notReplaced(name) : failed.getMessage()']),
 k('pause-is-always-whole',[P,'return left.compareTo(POLL) < 0 ? left : POLL;','return POLL;']),
],
store:[
 s('build-on-disk-waits-for-a-store',[W,HELD,'AND d.reason = ?)\n']),
 s('index-of-pending-only',[V,INDEX,"(run_id, generation) WHERE state IN ('pending');"]),
]};

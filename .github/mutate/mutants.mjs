const K='spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/',P=K+'LatePolicy.java',HP=K+'HeldPublication.java';
const V='spire-orchestrator/src/main/resources/db/migration/V182__work_delivery_wait_notice.sql',W='spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkItemSnapshot.java';
const K8S=':spire-runtime-k8s:test --tests *.LatePolicyTest --tests *.PermitNetworkTest --tests *.LatePodOrderTest --tests *.StoredPublicationTest';
const STORE=':spire-orchestrator:test --tests *.WorkBuildStoreIT --tests *.WorkDeliveryWaitShownIT';
const m=(tests,id,...edits)=>({id,tests,edits}),k=(id,...e)=>m(K8S,id,...e),s=(id,...e)=>m(STORE,id,...e);
const WHEN=`    WHEN ((OLD.state IN ('pending', 'publishing') AND OLD.reason IS NOT DISTINCT FROM 'build_store_unavailable')
        IS DISTINCT FROM (NEW.state IN ('pending', 'publishing') AND NEW.reason IS NOT DISTINCT FROM 'build_store_unavailable'))
`;
const INDEX="CREATE INDEX work_delivery_open_run ON work_delivery_effect(run_id, generation) WHERE state IN ('pending', 'publishing');";
const MARK='            anchors.markPermit(runId, permit.id());\n',OR='                .or(() -> withoutNetwork(unit, call)).or(() -> revoked(call));';
export const G={
policy:[
 k('deleted-policy-is-used',[P,'if (old.isEmpty() || old.orElseThrow().getMetadata().getDeletionTimestamp() != null) {','if (old.isEmpty()) {']),
 k('every-policy-is-the-same',[P,'return client.getKubernetesSerialization().clone(wanted).equals(client.getKubernetesSerialization().clone(there));','return true;']),
 k('no-policy-is-the-same',[P,'return client.getKubernetesSerialization().clone(wanted).equals(client.getKubernetesSerialization().clone(there));','return false;']),
 k('disk-reader-renews-too',[P,'if (HeldPublication.needsClaim(unit.spec()) || isSame(','if (isSame(']),
 k('request-has-the-clients-limit',[P,'                .withRequestTimeout((int) Math.max(1, leftUntil(deadline).toMillis()))\n','']),
 k('client-retries-by-itself',[P,'                .withRequestRetryBackoffLimit(0).build();','                .build();']),
 k('refusal-is-not-in-time',[P,'if (Thread.currentThread().isInterrupted() || !isTimeOver) {','if (Thread.currentThread().isInterrupted()) {']),
 k('push-keeps-the-policy-that-is-there',[P,'if (kind != LatePublisher.GATE || !isConflict(refused)) {','if (!isConflict(refused)) {']),
 k('pause-goes-over-the-deadline',[P,'Thread.sleep(left.compareTo(POLL) < 0 ? left : POLL);','Thread.sleep(POLL);']),
],
held:[
 k('no-network-is-a-fault',[HP,'.map(reason -> PublicationEnds.noWayToTheBuild(reason, call.lines()));','.map(Finalization::faulted);']),
 k('revoke-is-not-asked-again',[HP,OR,'                .or(() -> withoutNetwork(unit, call));']),
 k('network-after-the-mark',[HP,OR,'                .or(() -> revoked(call));'],
  [HP,MARK,MARK+'            Optional<Finalization> shut = withoutNetwork(unit, call);\n            if (shut.isPresent()) {\n                return shut;\n            }\n']),
],
store:[
 s('every-change-is-told',[V,WHEN,'    WHEN (true)\n']),
 s('only-pending-is-told',[V,WHEN,WHEN.replaceAll("IN ('pending', 'publishing')","IN ('pending')")]),
 s('index-is-gone',[V,INDEX,'']),
 s('index-of-other-states',[V,INDEX,INDEX.replace("'pending', 'publishing'","'pushed', 'proposing'")]),
 s('page-reads-pending-only',[W,"AND d.state IN ('pending', 'publishing') AND d.reason = ?","AND d.state IN ('pending') AND d.reason = ?"]),
],
ui:[
 m('','earlier-attempt-is-shown',['spire-ui/src/components/work-items/DeliveryEvidence.tsx','build.generation === item.generation && build.deliveryReason)','build.deliveryReason)']),
]};

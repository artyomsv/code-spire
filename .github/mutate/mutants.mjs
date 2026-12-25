const R='spire-run-worker/src/main/java/dev/codespire/runworker/',DR=R+'DeclinedRows.java',DP=R+'DeclinedPermits.java',HP=R+'HeldPublication.java';
const P='spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/LatePolicy.java';
const O='spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/',DS=O+'WorkDeliveryStores.java',V='spire-orchestrator/src/main/resources/db/migration/V182__work_delivery_wait_notice.sql';
const t=(module,...names)=>`:${module}:test `+names.map(n=>'--tests *.'+n).join(' ');
const WT=t('spire-run-worker','HeldBuildGiveBackTest','HeldBuildReportTest','HeldBuildStoreTest','HeldUnstartedPublicationTest','HeldBuildNextPermitTest','HeldPublicationRecoveryTest','HeldPublicationRowTest');
const KT=t('spire-runtime-k8s','LatePolicyTest','LatePolicyRequestsTest','PermitNetworkTest'),OT=t('spire-orchestrator','WorkDeliveryStoreIT','WorkDeliveryWaitShownIT','WorkBuildStoreIT');
const g=tests=>(id,...edits)=>({id,tests,edits}),w=g(WT),k=g(KT),o=g(OT);
const N='RunWorkStoreUnavailable.PUBLISHER_NOT_READY',SEEN='String cause = earlier == Earlier.A_PUBLISHER ? '+N+' : null;';
const LOCK='\n                        .lockResourceVersion(compared.getMetadata().getResourceVersion()).delete();\n                return true;\n            } catch (KubernetesClientException refused) {\n                if (isConflict(refused)) {';
const BOTH="reason IN ('build_store_unavailable', 'publisher_not_ready')",ONE="reason IN ('build_store_unavailable')";
export const G={
worker:[
 w('cause-is-not-written',[DR,'ps.setString(5, cause);','ps.setString(5, null);']),
 w('cause-is-not-read',[DR,'rows.getTimestamp(3).toInstant(), rows.getString(4)));','rows.getTimestamp(3).toInstant(), null));']),
 w('last-permit-blames-the-store',[HP,'worker.declined.decline(request, '+N+');','worker.declined.decline(request);']),
 w('unstarted-blames-the-store',[DP,'new Return(WAIT_AGAIN_UNSTARTED, '+N+')','new Return(WAIT_AGAIN_UNSTARTED, null)']),
 w('not-ready-blames-the-store',[HP,'String cause = NOT_READY.equals(said) ? '+N+' : null;','String cause = null;']),
 w('not-ready-ends-the-publication',[HP,'(STORE_UNAVAILABLE.equals(said) || NOT_READY.equals(said))','STORE_UNAVAILABLE.equals(said)']),
 w('seen-publisher-blames-the-store',[HP,SEEN,'String cause = null;']),
 w('no-link-does-not-blame-the-store',[HP,SEEN,'String cause = '+N+';']),
],
policy:[
 k('disk-reader-waits-20-seconds',[P,'return HeldPublication.needsClaim(unit.spec()) && DISK_WAIT.compareTo(renewWait) < 0 ? DISK_WAIT : renewWait;','return renewWait;']),
 k('delete-by-name-alone',[P,'\n                        .lockResourceVersion(compared.getMetadata().getResourceVersion()).delete();','.delete();']),
 k('changed-policy-is-a-refusal',[P,LOCK,LOCK.replace('if (isConflict(refused)) {','if (isConflict(refused) && compared == null) {')]),
 k('client-retries-by-itself',[P,'                .withRequestRetryBackoffLimit(0).build();','                .build();']),
],
store:[
 o('not-ready-silences-the-store',[DS,'if (isBack && unanswered.blamesTheStore()) {','if (isBack) {']),
 o('reason-is-always-the-store',[DS,'return unanswered.blamesTheStore() ? REASON : NOT_READY;','return REASON;']),
 o('permit-forgets-not-ready',[O+'WorkDeliveryPermits.java','CASE WHEN reason IN (?,?) THEN','CASE WHEN reason=? AND CAST(? AS text) IS NOT NULL THEN']),
 o('page-does-not-read-not-ready',[O+'WorkItemSnapshot.java','(d.reason = ? OR d.reason = ?','(CAST(? AS text) IS NULL OR d.reason = ?']),
 o('not-ready-is-not-told',[V,'OLD.'+BOTH,'OLD.'+ONE],[V,'NEW.'+BOTH,'NEW.'+ONE]),
]};

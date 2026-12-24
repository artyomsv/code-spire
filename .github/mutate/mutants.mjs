const O='spire-orchestrator/src/main/',LP='spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/LatePod.java',SN=O+'java/dev/codespire/orchestrator/work/WorkItemSnapshot.java',TR=O+'resources/db/migration/V182__work_delivery_wait_notice.sql',UI='spire-ui/src/components/work-items/WorkItemSteps.tsx';
const K8S=':spire-runtime-k8s:test --tests *Test',STORE=':spire-orchestrator:test --tests *.WorkBuildStoreIT --tests *.WorkItemChangeCoverageTest';
const WHEN='    WHEN ((OLD.state, OLD.reason) IS DISTINCT FROM (NEW.state, NEW.reason))\n';
const m=(id,tests,...edits)=>({id,tests,edits});
export const G={
k8s:[
 m('old-policy-stays',K8S,[LP,'            policies.withName(policy.getMetadata().getName()).delete();\n            policies.resource(policy).create();\n','']),
 m('push-takes-an-old-policy',K8S,[LP,'if (kind == LatePublisher.PUSH || exists.getCode()','if (exists.getCode()']),
],
store:[
 m('any-state-counts',STORE,[SN,"AND d.state IN ('pending', 'publishing') AND d.reason = ?","AND d.reason = ?"]),
 m('any-reason-counts',STORE,[SN,"('pending', 'publishing') AND d.reason = ?","('pending', 'publishing') AND CAST(? AS TEXT) IS NOT NULL"]),
 m('every-update-is-told',STORE,[TR,WHEN,'']),
 m('only-a-new-state-is-told',STORE,[TR,WHEN,'    WHEN (OLD.state IS DISTINCT FROM NEW.state)\n']),
 m('no-trigger',STORE,[TR,"CREATE TRIGGER work_item_changed_work_delivery_effect_update AFTER UPDATE ON work_delivery_effect FOR EACH ROW\n"+WHEN+"    EXECUTE FUNCTION notify_work_item_changed('work_item_id');",'SELECT 1;']),
],
ui:[
 m('step-shows-the-raw-reason','',[UI,'{workReason(waiting.deliveryReason!)}','{waiting.deliveryReason}']),
 m('step-says-nothing','',[UI,'<><DeliveryWait item={item} /><Delivery item={item} /></>','<Delivery item={item} />']),
 m('step-tells-of-an-older-attempt','',[UI,'build => current(item, build.generation) && build.deliveryReason','build => build.deliveryReason']),
],
};

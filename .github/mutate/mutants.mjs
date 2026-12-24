const O='spire-orchestrator/src/main/',LP='spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/LatePod.java',SN=O+'java/dev/codespire/orchestrator/work/WorkItemSnapshot.java',TR=O+'resources/db/migration/V182__work_delivery_wait_notice.sql',UI='spire-ui/src/components/work-items/WorkItemSteps.tsx';
const K8S=':spire-runtime-k8s:test --tests *Test',STORE=':spire-orchestrator:test --tests *.WorkBuildStoreIT --tests *.WorkDeliveryWaitShownIT';
const WHEN='    WHEN ((OLD.state, OLD.reason) IS DISTINCT FROM (NEW.state, NEW.reason))\n';
const m=(id,tests,...edits)=>({id,tests,edits});
export const G={
store:[
 m('any-state-counts',STORE,[SN,"AND d.state IN ('pending', 'publishing') AND d.reason = ?","AND d.reason = ?"]),
 m('any-reason-counts',STORE,[SN,"('pending', 'publishing') AND d.reason = ?","('pending', 'publishing') AND CAST(? AS TEXT) IS NOT NULL"]),
 m('only-a-new-state-is-told',STORE,[TR,WHEN,'    WHEN (OLD.state IS DISTINCT FROM NEW.state)\n']),
],
};

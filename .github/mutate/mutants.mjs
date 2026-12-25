const W='spire-run-worker/src/main/java/dev/codespire/runworker/',R='spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/RemovalTimes.java',L=W+'LongestWork.java',B=W+'RunAckBudget.java';
const at=tests=>(id,...e)=>({id,tests,edits:[e]});
const w=at(':spire-run-worker:test --rerun --tests *.RunAckBudget*Test'),k=at(':spire-runtime-k8s:test --rerun --tests *.RemovalTimesTest'),o=at(':spire-object-store:test --rerun --tests *.AddressGuardTest');
const SUM='UnitTeardown.DROP_FETCH_SECRET.plus(UnitTeardown.DESTROY_WAIT)';
const look=(id,kind)=>w(id,L,'aroundTheUnit(LaneWork.'+kind+')','budget.runtime.removalWindow(LaneWork.'+kind+')');
export const G={java:[
 k('k8s-pushing-run-without-the-secret',R,SUM,'UnitTeardown.DESTROY_WAIT'),
 k('k8s-pushing-run-without-the-destroy',R,SUM,'UnitTeardown.DROP_FETCH_SECRET'),
 look('read-only-run-without-the-registry','DRAFT'),
 look('pushing-run-without-the-registry','PUSHING_RUN'),
 look('held-build-without-the-registry','HELD_BUILD'),
 w('review-lane-age-ignores-the-longest-run',B,'        LongestWork.verify(longest.readOnlyRun(), reviews);\n',''),
 w('build-lane-age-ignores-the-longest-run',B,'            LongestWork.verify(longest.onTheBuildLane(), builds);\n',''),
 o('name-lookup-has-no-limit','spire-object-store/src/main/java/dev/codespire/objectstore/StoreAddressCheck.java','new LimitedLookup(lookup, limit)','lookup'),
 w('store-questions-without-the-lookup',W+'StoredBuilds.java','CALL_LIMIT.multipliedBy(3)','CALL_LIMIT.multipliedBy(2)'),
]};

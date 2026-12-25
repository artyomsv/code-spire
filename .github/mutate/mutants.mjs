const O='spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/';
const tests=':spire-orchestrator:test --rerun '+['SlotCount*Test','FactorySlotsTest','KnownPartitionsTest','RunWorkerStatus*Test','RunWorkersTest'].map(x=>'--tests *.'+x).join(' ');
const b=(id,...edits)=>({id,tests,edits});
const S=O+'SlotCount.java',L=O+'WorkerLoad.java',T=O+'WorkerStatusText.java';
export const G={breaks:[
 b('u1-no-handover-return',[S,'        if (holder.isHandover()) {\n            return Place.IN_THE_TOTAL;\n        }\n','']),
 b('u2-finished-is-not-kept',[S,'        if (holder.isHandover()) {\n            finished.add(holder.id());\n        }\n','']),
 b('u3-taken-counts-finished',[L,'return listed - finished + sent;','return listed + sent;']),
 b('u4-room-is-slots-less-taken',[L,'return slots - listed - sent;','return slots - taken();']),
 b('u5-id-as-it-is',[T,'return workerId != null && ID.matcher(workerId).matches() ? workerId : NO_ID;','return workerId;']),
 b('u6-arm-as-it-is',[T,'return arm != null && ARMS.contains(arm) ? arm : NO_ARM;','return arm;']),
 b('u7-isOneOlder-is-false',[S,'boolean isOneOlder = withSlots.stream().anyMatch(worker -> worker.partitions() == null);','boolean isOneOlder = false;']),
]};

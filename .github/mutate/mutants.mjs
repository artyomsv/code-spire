const O='spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/';
const tests=':spire-orchestrator:test --rerun '+['SlotCount*Test','FactorySlotsTest','KnownPartitionsTest','RunWorkerStatus*Test'].map(x=>'--tests *.'+x).join(' ');
const b=(id,...edits)=>({id,tests,edits});
const S=O+'SlotCount.java';
export const G={breaks:[
 b('t1-handover-ignores-onAGiver',[S,'return onAGiver.contains(holder.id()) ? Place.IN_A_LIST','return claim == Claim.AT_WORK ? Place.IN_A_LIST']),
 b('t2-no-AT_WORK-return',[S,'        if (claim == Claim.AT_WORK) {\n            return Place.IN_A_LIST;\n        }\n','']),
 b('t3-isOneOlder-is-false',[S,'boolean isOneOlder = withSlots.stream().anyMatch(worker -> worker.partitions() == null);','boolean isOneOlder = false;']),
 b('t4-onAGiver-without-isHeld',[S,'if (listing.isHeld() && giving.containsKey(worker.id())) {','if (giving.containsKey(worker.id())) {']),
 b('t5-deserializer-logs-the-exception',[O+'RunWorkerStatusDeserializer.java','LOG.errorf(WithoutText.of(undeserializable), ','LOG.errorf(undeserializable, ']),
 b('t6-consumer-logs-the-exception',[O+'RunWorkerStatusConsumer.java','LOG.warnf(WithoutText.of(unstored), ','LOG.warnf(unstored, ']),
]};

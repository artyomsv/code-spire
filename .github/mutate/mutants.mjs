const T='spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkerStatusText.java';
const tests=':spire-orchestrator:test --rerun '+['SlotCount*Test','FactorySlotsTest','KnownPartitionsTest','RunWorkerStatus*Test','RunWorkersTest'].map(x=>'--tests *.'+x).join(' ');
export const G={breaks:[{id:'u6-arm-as-it-is',tests,edits:[[T,'return arm != null && ARM.matcher(arm).matches() ? arm : NO_ARM;','return arm;']]}]};

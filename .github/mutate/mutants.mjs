const fresh=(()=>{
const O='spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/';
const at=t=>(id,...edits)=>({id,tests:t,edits}),or=(...t)=>':spire-orchestrator:test --rerun '+t.map(x=>'--tests *.'+x).join(' ');
const q=at(or('FactoryTopicQuestionIT','FactoryQueue*','KnownPartitionsTest','FactoryPlacementIT'));
const B=O+'WorkRunDispatcher.java',D=O+'WorkPrepareDispatcher.java',V=O+'WorkVerifyDispatcher.java',Q=O+'FactoryQueue.java',WT=O+'WorkTopic.java';
const claimB='        Claim claim=new Claim(itemId,turn,read,observed,turn.topic().get());\n',claimD='        Claim claim = new Claim(turn, effect, observed, remote, turn.topic().get());\n';
const A={orch:[
 q('1a-build-asks-before-observe',[B,'        var observed=transitions.observe(read);\n'+claimB,'        KnownPartitions early=turn.topic().get();\n        var observed=transitions.observe(read);\n'+claimB.replace('turn.topic().get()','early')]),
 q('1b-draft-asks-before-observe',[D,'        WorkItemTransitions.Observation observed = transitions.observe(read.sourceId(), read.issue());\n','        KnownPartitions early = turn.topic().get();\n        WorkItemTransitions.Observation observed = transitions.observe(read.sourceId(), read.issue());\n'],[D,claimD,claimD.replace('turn.topic().get()','early')]),
 q('2a-build-asks-inside-the-claim',[B,claimB+'        Claimed claimed=QuarkusTransaction.requiringNew().call(()->claim(claim));','        Claimed claimed=QuarkusTransaction.requiringNew().call(()->claim(new Claim(itemId,turn,read,observed,turn.topic().get())));']),
 q('2b-draft-asks-inside-the-claim',[D,claimD+'        Claimed claimed = QuarkusTransaction.requiringNew().call(() -> claim(claim));','        Claimed claimed = QuarkusTransaction.requiringNew().call(() -> claim(new Claim(turn, effect, observed, remote, turn.topic().get())));']),
 q('2c-check-asks-inside-the-claim',[V,'        KnownPartitions known = turn.topic().get();\n        Claimed claimed = QuarkusTransaction.requiringNew().call(() -> claim(turn, known));','        Claimed claimed = QuarkusTransaction.requiringNew().call(() -> claim(turn, turn.topic().get()));']),
 q('3-build-asks-before-holds-back',[B,'        if(retryStores.holdsBack(itemId,attempt) ||','        KnownPartitions early=turn.topic().get();\n        if(retryStores.holdsBack(itemId,attempt) ||'],[B,claimB,claimB.replace('turn.topic().get()','early')]),
 q('4-pass-never-remembers-silence',[WT,'            isSilent.set(!known.isKnown());\n','']),
 q('5-pass-remembers-a-known-count',[WT,'        AtomicBoolean isSilent = new AtomicBoolean();\n','        java.util.concurrent.atomic.AtomicReference<KnownPartitions> kept = new java.util.concurrent.atomic.AtomicReference<>();\n'],[WT,'isSilent.get() ? KnownPartitions.UNKNOWN : partitions();','kept.get() != null ? kept.get() : partitions();'],[WT,'isSilent.set(!known.isKnown());','kept.set(known);']),
 q('6-new-supplier-for-each-row',[Q,'order.isStillFirst(row, now), askedInThisPass)','order.isStillFirst(row, now), topic.forOnePass())']),
]};

return A.orch;})();
const old=(()=>{
const W='spire-run-worker/src/main/java/dev/codespire/runworker/',O='spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/';
const at=t=>(id,...edits)=>({id,tests:t,edits}),or=(...t)=>':spire-orchestrator:test --rerun '+t.map(x=>'--tests *.'+x).join(' ');
const p=at(or('KnownPartitionsTest','SlotCount*Test','FactorySlotsTest','FactoryPlacementIT','FactoryQueue*','RunPlacement*','WorkPrepare*','WorkVerifyTransportTest'));
const s=at(or('RunWorker*Test','FactoryPlacementIT')),t=at(or('WorkTopicTest'));
const w=at(':spire-run-worker:test --rerun --tests *.RunTopics*Test --tests *.TopicPartitionsTest --tests *.RunWorkerStatus*Test --tests *.WorkPartitionsTest');
const KP=O+'KnownPartitions.java',SC=O+'SlotCount.java',RW=O+'RunWorkers.java',CO=O+'RunWorkerStatusConsumer.java',PL=O+'RunPlacement.java',WT=O+'WorkTopic.java',RT=W+'RunTopics.java';
const A={
orch:[
 p('1-target-is-always-the-usage',[KP,'        if (!isKnown()) {\n            return RunTarget.BY_KEY;\n        }\n        RunTarget chosen = usage.target(commandId);\n        return chosen.partition() != null ? chosen : new RunTarget(null, Math.floorMod(commandId.hashCode(), count));','        return usage.target(commandId);']),
 p('2-within-returns-this',[SC,'return known.isKnown() ? new Workers(all.stream().map(worker -> worker.within(known)).toList()) : this;','return this;']),
 p('3-place-without-the-owners',[SC,' && owners.containsKey(holder.partition())\n','\n']),
 p('4-past-the-limit-without-nowhere',[SC,' && count.placeOf(holder) == Place.NOWHERE','']),
 s('5a-forgets-a-row-of-an-open-command',[RW,'make_interval(secs => ?) AND NOT " + IS_OPEN,','make_interval(secs => ?)",']),
 s('5b-forgets-the-worker-of-an-open-command',[RW,'\n                        + " AND NOT EXISTS (SELECT 1 FROM run_worker_hold h WHERE h.worker_id = w.worker_id AND " + IS_OPEN + ")")) {',')) {']),
 s('5c-any-row-keeps-its-worker',[RW,'WHERE h.worker_id = w.worker_id AND " + IS_OPEN + ")")) {','WHERE h.worker_id = w.worker_id)")) {']),
 s('6a-negative-partition-is-taken',[CO,'partition < 0 || partition > HIGHEST_PARTITION','partition > HIGHEST_PARTITION']),
 s('6b-too-high-partition-is-taken',[CO,'partition < 0 || partition > HIGHEST_PARTITION','partition < 0']),
 s('7-list-is-not-looked-at',[O+'RunWorkerStatusDeserializer.java','            requireWholeNumbers(written, "partitions");\n','']),
 t('11-topic-logs-the-exception',[WT,'LOG.warnf("the broker did not say','LOG.warnf(failure, "the broker did not say']),
 p('13-broker-is-asked-after-the-lock',[PL,'KnownPartitions known = topic.partitions();','KnownPartitions known = KnownPartitions.UNKNOWN;'],[PL,'slots.leastLoaded(c, runId, known)','slots.leastLoaded(c, runId, topic.partitions())']),
 p('14a-placement-stores-no-partition',[PL,'ps.setObject(2, target.partition(), Types.INTEGER);','ps.setObject(2, null, Types.INTEGER);']),
 p('14b-draft-stores-no-partition',[O+'WorkPrepareDispatcher.java','ps.setObject(2, target.partition(), ','ps.setObject(2, null, ']),
 p('14c-build-stores-no-partition',[O+'WorkRunDispatcher.java','ps.setObject(6,reservation.target().partition(),','ps.setObject(6,null,']),
 p('14d-check-stores-no-partition',[O+'WorkVerifyDispatcher.java','ps.setObject(4, target.partition(), ','ps.setObject(4, null, ']),
],
work:[
 w('8-unmade-client-is-not-tried-again',[RT,'            pending = topics;\n','']),
 w('9-refused-setting-is-repeated',[RT,'from 1 to " + Integer.MAX_VALUE\n','from 1 to " + Integer.MAX_VALUE + " (" + value + ")"\n']),
 w('10-kinds-with-the-message',[RT,'kinds.add(cause.getClass().getSimpleName());','kinds.add(cause.getClass().getSimpleName() + ": " + cause.getMessage());']),
]};

return A.orch;})();
export const G={fresh,old};

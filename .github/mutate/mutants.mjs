const O='spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/';
const at=t=>(id,...edits)=>({id,tests:t,edits}),or=(...t)=>':spire-orchestrator:test --rerun '+t.map(x=>'--tests *.'+x).join(' ');
const q=at(or('FactoryTopicQuestionIT','FactoryQueue*','KnownPartitionsTest','FactoryPlacementIT')),t=at(or('WorkTopicTest'));
const B=O+'WorkRunDispatcher.java',D=O+'WorkPrepareDispatcher.java',V=O+'WorkVerifyDispatcher.java',Q=O+'FactoryQueue.java',WT=O+'WorkTopic.java';
const claimB='        Claim claim=new Claim(itemId,turn,read,observed,turn.topic().get());\n',claimD='        Claim claim = new Claim(turn, effect, observed, remote, turn.topic().get());\n';
export const G={orch:[
 q('1a-build-asks-before-observe',[B,'        var observed=transitions.observe(read);\n'+claimB,'        KnownPartitions early=turn.topic().get();\n        var observed=transitions.observe(read);\n'+claimB.replace('turn.topic().get()','early')]),
 q('1b-draft-asks-before-observe',[D,'        WorkItemTransitions.Observation observed = transitions.observe(read.sourceId(), read.issue());\n','        KnownPartitions early = turn.topic().get();\n        WorkItemTransitions.Observation observed = transitions.observe(read.sourceId(), read.issue());\n'],[D,claimD,claimD.replace('turn.topic().get()','early')]),
 q('2a-build-asks-inside-the-claim',[B,claimB+'        Claimed claimed=QuarkusTransaction.requiringNew().call(()->claim(claim));','        Claimed claimed=QuarkusTransaction.requiringNew().call(()->claim(new Claim(itemId,turn,read,observed,turn.topic().get())));']),
 q('2b-draft-asks-inside-the-claim',[D,claimD+'        Claimed claimed = QuarkusTransaction.requiringNew().call(() -> claim(claim));','        Claimed claimed = QuarkusTransaction.requiringNew().call(() -> claim(new Claim(turn, effect, observed, remote, turn.topic().get())));']),
 q('2c-check-asks-inside-the-claim',[V,'        KnownPartitions known = turn.topic().get();\n        Claimed claimed = QuarkusTransaction.requiringNew().call(() -> claim(turn, known));','        Claimed claimed = QuarkusTransaction.requiringNew().call(() -> claim(turn, turn.topic().get()));']),
 q('3-build-asks-before-holds-back',[B,'        if(retryStores.holdsBack(itemId,attempt) ||','        KnownPartitions early=turn.topic().get();\n        if(retryStores.holdsBack(itemId,attempt) ||'],[B,claimB,claimB.replace('turn.topic().get()','early')]),
 q('4-pass-never-remembers-silence',[WT,'            isSilent.set(!known.isKnown());\n','']),
 q('5-pass-remembers-a-known-count',[WT,'        AtomicBoolean isSilent = new AtomicBoolean();\n','        java.util.concurrent.atomic.AtomicReference<KnownPartitions> kept = new java.util.concurrent.atomic.AtomicReference<>();\n'],[WT,'isSilent.get() ? KnownPartitions.UNKNOWN : partitions();','kept.get() != null ? kept.get() : partitions();'],[WT,'isSilent.set(!known.isKnown());','kept.set(known);']),
 q('6-new-supplier-for-each-row',[Q,'order.isStillFirst(row, now), askedInThisPass)','order.isStillFirst(row, now), topic.forOnePass())']),
 t('7-topic-waits-60-seconds',[WT,'LIMIT = Duration.ofSeconds(2);','LIMIT = Duration.ofSeconds(60);']),
]};

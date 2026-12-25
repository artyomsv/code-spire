const W='spire-run-worker/src/main/java/dev/codespire/runworker/',O='spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/';
const at=t=>(id,...edits)=>({id,tests:t,edits});
const o=at(':spire-orchestrator:test --rerun --tests *.SlotCount*Test --tests *.RunPlacement* --tests *.FactoryQueueSnapshotIT --tests *.FactoryPlacementIT --tests *.FactoryQueueManualRunIT');
const w=at(':spire-run-worker:test --rerun --tests *.RunTopics*Test --tests *.TopicPartitionsTest');
const SC=O+'SlotCount.java',PL=O+'RunPlacement.java',TP=W+'TopicPartitions.java',RT=W+'RunTopics.java';
export const G={
orch:[
 o('lost-partitions-are-not-checked',[SC,' && !lostItsPartitions(worker) ?',' ?']),
 o('worker-without-partitions-lost-them',[SC,' && !worker.partitions().isEmpty() && !giving',' && !giving']),
 o('placement-without-the-queue-lock',[PL,'            tryTheQueue(c);\n','']),
 // A million turns and not an endless loop, each with its pause.
 o('queue-lock-is-waited-for',[PL,'turn <= tries','turn <= 1_000_000'],[PL,'turn < tries','turn < 1_000_000']),
 o('queue-lock-is-tried-once',[PL,'turn <= tries','turn <= 1']),
 o('choice-is-not-committed',[PL,'            c.commit();\n','']),
 o('every-worker-is-listed',[O+'RunWorkers.java','WHERE worker_id = ANY(?) ORDER','WHERE (worker_id = ANY(?) OR true) ORDER']),
],
work:[
 w('retriable-does-not-pass',[TP,'failure instanceof RetriableException || ','']),
 w('replication-factor-does-not-pass',[TP,'failure instanceof RetriableException || failure instanceof InvalidReplicationFactorException','failure instanceof RetriableException']),
 w('topic-exists-does-not-pass',[TP,'\n                || failure instanceof TopicExistsException;',';']),
 w('drain-tries-again',[RT,' || hand.isDraining()) {',') {']),
 w('stopped-try-is-news',[RT,'        if (isStopping) {\n            return; // The stop closed the client, so the failures say nothing of the broker.\n        }\n','']),
 w('pending-stays',[RT,'"%s has enough partitions now", topic));\n        pending = passing(failures);\n','"%s has enough partitions now", topic));\n']),
 // Without the return the code does not compile, so the try goes on with no client.
 w('failed-client-goes-on',[RT,'the next try follows", kindsOf(unresolved));\n            return;','the next try follows", kindsOf(unresolved));\n            admin = null;']),
 w('stop-leaves-the-client-open',[RT,'if (admin != null) {\n            admin.close(Duration.ZERO);','if (admin != null) {\n            open = null;']),
]};

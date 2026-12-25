const W='spire-run-worker/src/main/java/dev/codespire/runworker/',O='spire-orchestrator/src/main/java/dev/codespire/orchestrator/',C='spire-contract/src/main/java/dev/codespire/contract/';
const t=(m,...x)=>':'+m+':test --rerun '+x.map(y=>'--tests *.'+y).join(' ');
const CT=t('spire-contract','HostPlaceTest','RunWorkHeldElsewhereWireTest');
const O3=t('spire-orchestrator','FactoryQueueHostsTest','FactoryTwoHostsIT','KnownPartitionsTest','RunHostStatusTest','SlotCountHostStatesTest','SlotCountHostTest','WorkBuildPlaceIT','WorkLandFixRetryStoreIT','WorkStepHostIT');
const O4=t('spire-orchestrator','WorkMisplacedIT');
const RW=t('spire-run-worker','HeldElsewhereTest','HeldElsewherePermitTest','RenamedHostTest','RunWorkerStatusReporterTest','StoredWorkPlaceTest');
const b=(tests)=>(id,...edits)=>({id,tests,edits});
const c=b(CT),o=b(O3),p=b(O4),r=b(RW);
const HP=C+'store/HostPlace.java',SC=O+'work/SlotCount.java',KP=O+'work/KnownPartitions.java',FS=O+'work/FactorySlots.java',FO=O+'work/FactoryOrder.java',FQ=O+'work/FactoryQueue.java',QR=O+'work/FactoryQueueRows.java',WS=O+'work/WorkStarts.java',WM=O+'work/WorkMisplaced.java',RD=O+'work/WorkRunDispatcher.java',PJ=O+'factory/FactoryRunProjection.java',RR=O+'factory/RunResource.java';
const HE=W+'HeldElsewhere.java',DI=W+'RunDispatcher.java';
const ARM=' || !place.contains(":") && host.startsWith(place + ":")';
const ALWAYS=[HP,'return place == null || host == null','return true || place == null || host == null'];
const ABSENT='        if (claim == Claim.ORPHAN && !isReadByAll(hosts, hostOfOrphan(holder.id()))) {\n            return Place.OF_AN_ABSENT_WORKER;\n        }\n';
const GIVEN='            if (elsewhere.isGivenBack(message, command)) return RunExecution.DONE;\n';
const LISTED='            isListed = true;\n            // Told before the claim and until the result is sent: the orchestrator counts the slot of this worker by it.\n            laneWork.enter(command);\n            status.report();\n';
const SENT='        if (isSent(answer.orElseThrow())) {\n            RunExecution.ack(message);\n        }\n';
const ARGS='runId, FAILED, DISPATCH_FAILED, detail, runId, QUEUED, DISPATCH_UNCERTAIN)';
const STATUS='failure_detail = ?, ended_at = now()\n                 WHERE run_id = ? AND status IN (?, ?)';
const END='(CAST(? AS timestamptz) IS NULL OR expires_at = CAST(? AS timestamptz))';
export const G={
one:[
 c('3.1-contract-arm-alone-reads-nothing',[HP,ARM,'']),
 c('3.2-contract-every-host-reads-all',ALWAYS),
 c('4.27-type-without-a-name',[C+'event/RunResult.java',',\n        @JsonSubTypes.Type(value = RunWorkHeldElsewhere.class, name = "RunWorkHeldElsewhere")','']),
 o('3.1-orchestrator-arm-alone-reads-nothing',[HP,ARM,'']),
 o('3.2-orchestrator-every-host-reads-all',ALWAYS),
 o('3.5-broken-host-is-kept',[O+'work/RunWorkerStatusConsumer.java','\n                || namesABrokenHost(status)) {',') {']),
 o('3.6-host-is-not-updated',[O+'work/RunWorkers.java',',\n                       host = EXCLUDED.host','']),
 o('3.7-broken-place-is-recorded',[O+'factory/RunPlaces.java','isKept && HostPlace.isValid(place.host()) ?','isKept ?']),
 o('3.8-handover-always-in-the-total',[SC,'return isForSome ? Place.ON_ITS_HOST : Place.IN_THE_TOTAL;','return Place.IN_THE_TOTAL;']),
 o('3.9-place-read-by-all-on-a-host',[SC,'!isReadByAll(hosts, holder.place()) && ','']),
 o('3.10-no-reader-is-not-asked',[SC,' && readers(holder.place()).findAny().isPresent()','']),
 o('3.11-finished-and-reserved-are-two',[O+'work/WorkerLoad.java','Math.max(finished, reserved)','(finished + reserved)']),
 o('3.12-first-reader-keeps-the-slot',[SC,'.forEach(place -> mostFree(place).ifPresent(','.forEach(place -> readers(place).sorted().findFirst().ifPresent(']),
 o('3.13-target-of-any-host',[FS,'return readers(place).max(','return workers.stream().max(']),
 o('3.14-by-key-to-any-host',[KP,'        if (!usage.isReadByAll(place)) {\n            throw new NoRoomOnItsHost();\n        }\n','']),
 o('3.15-never-by-key',[KP,'if (!usage.isReadByAll(place)) {','if (true) {']),
 o('3.16-claim-overfills-a-host',[FS,'        if (now.usage().free(turn.place()) == 0) {\n            throw new NoRoomOnItsHost();\n        }\n','']),
],
two:[
 o('3.17-full-host-row-is-first',[FO,' && found.usage().free(other.place()) > 0','']),
 o('3.18-row-without-room-is-tried',[FQ,'if (usage.free(row.place()) == 0) {','if (false) {']),
 o('3.19-filled-place-is-tried-again',[FQ,'} else if (full.contains(row.place())) {','} else if (false) {']),
 o('3.20-null-place-is-full',[FQ,'if (row.place() != null) { // Null','if (true) { // Null']),
 o('3.21-passed-by-is-not-settled',[FQ,'Stream.concat(order.left().stream(), passedBy.stream())','order.left().stream()']),
 o('3.22-check-row-without-host',[QR,"SELECT 'CHECK' AS kind, e.attempt_id, e.work_item_id, w.repository_id, e.created_at, r.held_host","SELECT 'CHECK' AS kind, e.attempt_id, e.work_item_id, w.repository_id, e.created_at, NULL::text"]),
 o('3.23-build-row-without-host',[QR,"'FIRST_BUILD' END, e.attempt_id, e.work_item_id, w.repository_id, e.created_at, r.held_host","'FIRST_BUILD' END, e.attempt_id, e.work_item_id, w.repository_id, e.created_at, NULL::text"]),
 o('3.24-handover-without-host',[O+'work/SlotRows.java','false, true, r.held_host"','false, true, NULL::text"']),
 o('3.25-claim-does-not-ask-the-host',[RD,'claim.turn().at(starts.placeOf(c,history))','claim.turn()']),
 o('3.26-land-fix-has-a-start',[WS,'        if (WorkItemTransitions.entryMode(history).fixesPullRequest()) {\n            return Optional.empty();\n        }\n','']),
 o('3.27-one-failure-ends-the-fill',[WS,'            try {\n                fill(row);\n            } catch (RuntimeException failure) {\n                LOG.errorf(failure, "the start of the build of attempt %s is not known; the next pass tries again", row.attempt());\n            }\n','            fill(row);\n']),
 o('3.28-stale-row-gets-a-start',[WS,'isCurrent ? startOf(c, history).orElse(null) : null','startOf(c, history).orElse(null)']),
 o('3.29-no-absent-worker',[SC,ABSENT,'']),
 o('3.30-absent-also-with-one-host',[SC,'claim == Claim.ORPHAN && !isReadByAll(hosts, hostOfOrphan(holder.id()))','claim == Claim.ORPHAN']),
 o('3.31-absent-takes-no-slot',[SC,'        ofAbsentWorkers.forEach(host -> mostFree(host).ifPresent(id -> sent.merge(id, 1, Integer::sum)));\n','']),
 o('3.32-absent-is-reserved',[SC,'mostFree(host).ifPresent(id -> sent.merge(','mostFree(host).ifPresent(id -> reserved.merge(']),
 o('3.33-any-host-of-two',[SC,'return of.size() == 1 ? of.iterator().next() : null;','return of.iterator().next();']),
 o('3.34-arm-goes-first',[SC,'.sorted(Comparator.reverseOrder())','.sorted()']),
 o('3.35-wanted-slot-is-taken',[FS,'                            .thenComparing(worker -> worker.free() == 0 || !isWanted(worker, place))\n','']),
 o('3.36-passed-by-stays-given',[FQ,'                    order.passedBy(row);\n','']),
],
three:[
 p('4.19-saga-ignores-it',[O+'factory/RunResultSaga.java','        if (result instanceof RunWorkHeldElsewhere givenBack) {\n            misplaced.onHeldElsewhere(givenBack);\n            return;\n        }\n','']),
 p('4.20-place-is-not-learned',[WM,'                runs.heldAt(given.heldRunId(), given.place());\n','']),
 p('4.21-broken-place-is-learned',[WM,'if (HostPlace.isValid(given.place())) {','if (true) {']),
 p('4.22a-keeps-expires_at',[WM,' expires_at = NULL,','']),
 p('4.22b-keeps-sent_at',[WM,' sent_at = NULL,','']),
 p('4.22c-keeps-sent_limit_seconds',[WM,' sent_limit_seconds = NULL,','']),
 p('4.22d-keeps-dispatched_to',[WM,' dispatched_to = NULL,','']),
 p('4.22e-keeps-dispatched_partition',[WM,', dispatched_partition = NULL"','"']),
 p('4.22f-keeps-the-reason',[WM,"UPDATE work_verify_effect SET state = 'pending', reason = NULL,","UPDATE work_verify_effect SET state = 'pending',"]),
 p('4.23-new-age',[WM,' expires_at = NULL,',' created_at = now(), expires_at = NULL,']),
 p('4.24-any-status-goes-back',[PJ,STATUS,STATUS.replace(' AND status IN (?, ?)','')],[PJ,ARGS,ARGS.replace(', QUEUED, DISPATCH_UNCERTAIN','')]),
 p('4.25-another-cause',[PJ,ARGS,ARGS.replace('DISPATCH_FAILED','"RUNTIME_UNAVAILABLE"')]),
 p('4.26-only-queued',[PJ,ARGS,ARGS.replace('DISPATCH_UNCERTAIN','QUEUED')]),
 p('4.36-end-is-not-compared',[WM,END,'(CAST(? AS timestamptz) IS NULL OR CAST(? AS timestamptz) IS NOT NULL)']),
 p('4.37-no-end-is-refused',[WM,'CAST(? AS timestamptz) IS NULL OR','CAST(? AS timestamptz) IS NOT NULL AND']),
 p('4.38-keeps-the-first-start',[RD,'SET started_at=now(),work_item_id','SET work_item_id']),
 p('4.39-waiting-build-is-not-cancelled',[RR,'if (!cancels.isSentAgain(runId)) {','if (true) {']),
 p('4.40-waiting-build-is-steered',[RR,'        requireLive(runId, "steered");\n','        if (!cancels.isSentAgain(runId)) {\n            requireLive(runId, "steered");\n        }\n']),
],
four:[
 r('3.3-ready-without-a-host',[W+'StoredWork.java','place.at(worker.host.placeOf(place.kind() == HeldIn.Kind.STORE))','place']),
 r('3.4-status-without-a-host',[W+'RunWorkerStatusReporter.java','isStopping, host.id());','isStopping, null);']),
 r('3.37-renaming-without-factory_run',[W+'HeldHosts.java',",\n                        \"UPDATE orchestrator.factory_run SET held_host='%1$s' WHERE held_host='%2$s';\"",'']),
 r('4.1-never-given-back',[DI,GIVEN,'']),
 r('4.2-listed-before-the-question',[DI,GIVEN+LISTED,LISTED+GIVEN]),
 r('4.3-acknowledged-first',[HE,SENT,'        RunExecution.ack(message);\n        isSent(answer.orElseThrow());\n']),
 r('4.4-acknowledged-unsent',[HE,SENT,'        isSent(answer.orElseThrow());\n        RunExecution.ack(message);\n']),
 r('4.5-drain-is-not-asked',[HE,'hand.isDraining() || ','']),
 r('4.6-stopping-worker-answers',[HE,'        if (registry.isStopping()) {\n            return false; // Each kind of work leaves its command to the next worker by itself.\n        }\n','']),
 r('4.7-claimed-goes-back',[HE,'claims.taken(need.runId(), slot) || ','']),
 r('4.8-dropped-is-asked',[HE,'isReadFromAnyHost && row.isDropped() || ','']),
 r('4.9-gone-object-is-whole',[HE,'return stored.isWhole(need.heldRunId());','return true;']),
 r('4.10-stored-is-never-read',[HE,'return stored.isWhole(need.heldRunId());','return false;']),
 r('4.11-store-is-not-learned',[HE,'        stored.learn(need.runId(), need.store()); // This worker may never have heard of the store.\n','']),
 r('4.12-any-arm-reads-the-store',[HE,' && host.armOfDropped() != null','']),
],
five:[
 r('4.13-arm-is-not-asked',[HE,'        if (!host.arm().equals(row.arm())) {\n            return false;\n        }\n','']),
 r('4.14a-released-has-a-place',[HE,' AND released_at IS NULL','']),
 r('4.14b-release-pending-has-a-place',[HE,' AND NOT release_pending','']),
 r('4.15-permit-is-declined-again',[HE,'!isSaidBefore(request.runId()) && ','']),
 r('4.16-declined-before-the-report',[HE,'results.report(answer.orElseThrow())\n                && declined.decline(request, RunWorkStoreUnavailable.HELD_ELSEWHERE)','declined.decline(request, RunWorkStoreUnavailable.HELD_ELSEWHERE)\n                && results.report(answer.orElseThrow())']),
 r('4.17-publishing-is-answered',[HE,'.filter(Row::isReady)','']),
 r('4.18-permit-is-claimed',[W+'WorkRunWorker.java','!elsewhere.isLeftToItsHost(request) && ','']),
 r('4.28-disk-is-not-asked',[HE,' || isOnThisDisk(need.heldRunId(), row)','']),
 r('4.29-stored-is-not-asked-on-disk',[HE,'return runtime.discoverUnits()','return !row.isStored() && runtime.discoverUnits()']),
 r('4.30-silent-runtime-throws',[HE,'                    row.host());\n            return false;','                    row.host());\n            throw unanswered;']),
 r('4.31-stop-in-the-question',[HE,'        if (registry.isStopping()) {\n            return true; // The stop may have cut the question to the store, and the answer would then name too few hosts.\n        }\n','']),
 r('4.32-stop-in-the-question-of-a-permit',[HE,'        if (registry.isStopping()) {\n            return true; // As in isGivenBack. The stop hands the permit back without a place.\n        }\n','']),
 r('4.33-stop-goes-on-trying',[HE,'registry.isStopping() || hand','hand']),
 r('4.34-cancelled-goes-back',[HE,' || claims.taken(need.runId(), RunDispatcher.CANCEL_SLOT)','']),
 r('4.35-check-without-its-end',[HE,'check.expiresAt()','null']),
]};

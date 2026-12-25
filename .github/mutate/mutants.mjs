const O='spire-orchestrator/src/main/java/dev/codespire/orchestrator/',OW=O+'work/',RW='spire-run-worker/src/main/java/dev/codespire/runworker/',UI='spire-ui/src/components/work-items/';
const t=(m,...x)=>':'+m+':test --rerun '+x.map(y=>'--tests *.'+y).join(' ');
const OT=t('spire-orchestrator','FactoryQueueHostsTest','FactoryTwoHostsIT','WorkDeliveryHostIT','WorkDeliveryWaitShownIT','WorkGivenBackAgainIT','WorkHostWaitIT','WorkHostWaitSettingTest','WorkHostWaitSingleBuildIT');
const RT=t('spire-run-worker','HeldPlacesTest','RenamedHostTest','ScheduledEmitterStartupTest','ScheduledWorkIsDeclaredTest');
const CHART='bash ./deploy/helm/spire/tests/render.sh --self-test';
const PANEL="set -o pipefail; cd spire-ui && NO_COLOR=1 npx vitest run src/components/work-items/DecisionPanel.test.tsx --reporter=verbose 2>&1 | sed -E 's/^ *✓/PASS/; s/^ *×/FAIL/'";
const b=(tests)=>(id,...edits)=>({id,tests,edits});
const o=b(OT),r=b(RT),c=b(CHART),u=b(PANEL);
const HW=OW+'WorkHostWait.java',QR=OW+'FactoryQueueRows.java',WM=OW+'WorkMisplaced.java',DH=OW+'WorkDeliveryHosts.java',DS=OW+'WorkDeliveryStores.java',QV=OW+'FactoryQueueView.java',QA=OW+'FactoryQueueAttentionRows.java',HP=RW+'HeldPlaces.java',V='spire-orchestrator/src/main/resources/db/migration/V185__host_wait.sql';
const BACK=" AND (e.given_back_at IS NULL OR e.given_back_at <= now() - INTERVAL '1 minute'\n                   OR EXISTS (SELECT 1 FROM run_worker))";
const STARTS="LEFT JOIN factory_run r ON r.run_id = e.start_run_id\n             WHERE e.state = 'pending'";
const SINCE=', waits_for_host_since ="\n            + " CASE WHEN NOT EXISTS (SELECT 1 FROM run_worker) THEN waits_for_host_since END"';
const AWAY="'build_store_unavailable', 'publisher_not_ready', 'build_host_away'";
const MADE='HeldHosts.isMadeHere(runtime, unit, build.isStored()) && ';
export const G={
one:[
 o('1-checks-do-not-end',[HW,'        endChecks();\n','']),
 o('2-builds-do-not-end',[HW,'        each(over(), this::endBuild);\n','']),
 o('3-owed-is-not-told',[HW,'        each(owed(), this::askAPerson);\n','']),
 o('4-step-starts-without-its-start',[HW,'boolean needsItsStart = WorkStepAssembly.buildsStep(item) && item.steps().chainRun().isPresent();','boolean needsItsStart = false;']),
 o('5-old-build-is-not-held',[HW,'                    WorkRunHoldOutbox.holdRun(c, rs.getString(1));\n','']),
 o('6-clock-from-the-age',[HW,'THEN now() END"','THEN created_at END"']),
 o('7-clock-is-never-cleared',[HW,'(waits_for_host_since IS NULL) = (attempt_id = ANY(?))','waits_for_host_since IS NULL AND attempt_id = ANY(?)']),
 o('8-given-back-is-not-counted',[HW,'(found.usage().isGated() ? awayIn(found) : givenBackIn(c, table)).toArray()','awayIn(found).toArray()']),
 o('9-setting-is-not-checked',[HW,'if (limit.toSeconds() < 1 || limit.getNano() != 0) {','if (false) {']),
 o('10-away-with-no-worker',[OW+'FactorySlots.java','!workers.isEmpty() && readers(place)','readers(place)']),
 o('11-held-build-is-a-start',[OW+'WorkVerifyHistory.java',' && !WorkRunHoldOutbox.isHeld(c, previous.runId())','']),
 o('12-assembly-takes-a-held-build',[O+'factory/WorkRunAssembly.java','step==null && verifyHistory.canStartFrom(c,p)','step==null && dev.codespire.orchestrator.work.WorkVerifyHistory.checkpointReadable(p.verification())']),
 o('13-check-goes-at-once',[QR,"e.state = 'pending' AND e.needs_slot"+BACK,"e.state = 'pending' AND e.needs_slot"]),
 o('14-build-goes-at-once',[QR,STARTS+BACK,STARTS]),
 o('15-old-wait-is-cleared',[WM,SINCE,', waits_for_host_since = NULL"']),
 o('16-old-wait-always-stays',[WM,SINCE,'"']),
 o('17-delivery-asks-no-host',[OW+'WorkDelivery.java','(deliveryHosts.mustWait(id,effect.run()) || deliveryStores.mustWait(id,effect.run()))','deliveryStores.mustWait(id,effect.run())']),
 o('18-away-with-nobody-known',[DH,'return isAnyKnown;','return true;']),
],
two:[
 o('19a-stopped-worker-counts',[DH,'NOT w.is_stopped AND ','']),
 o('19b-silent-worker-counts',[DH,'w.seen_at > now() - make_interval(secs => ?) AS','make_interval(secs => ?) IS NOT NULL AS']),
 o('20-lane-off-is-away',[DH,'AS is_at_work"','AND w.build_slots > 0 AS is_at_work"']),
 o('21a-wrong-host-is-away',[DS,'equals(unanswered.cause()) ? null : NOT_READY','equals(unanswered.cause()) ? WorkDeliveryHosts.REASON : NOT_READY']),
 o('21b-wrong-host-is-not-ready',[DS,'equals(unanswered.cause()) ? null : NOT_READY','equals(unanswered.cause()) ? NOT_READY : NOT_READY']),
 o('22-trigger-without-the-reason',[V,'OLD.reason IN ('+AWAY,"OLD.reason IN ('build_store_unavailable', 'publisher_not_ready'"],[V,'NEW.reason IN ('+AWAY,"NEW.reason IN ('build_store_unavailable', 'publisher_not_ready'"]),
 o('23-page-does-not-say-it',[OW+'WorkItemSnapshot.java','ps.setString(2, WorkDeliveryHosts.REASON);','ps.setString(2, WorkDeliveryStores.NOT_READY);']),
 o('24-goes-by-its-index',[QV,'boolean goes = gone < usage.free() && goneTo.getOrDefault(row.place(), 0L) < usage.free(row.place());','boolean goes = index < usage.free();']),
 o('25-goes-without-its-host',[QV,' && goneTo.getOrDefault(row.place(), 0L) < usage.free(row.place())','']),
 o('26-line-never-says-away',[QV,'return usage.isAway(place) ? HOST_AWAY : WAITING_FOR_SLOT;','return WAITING_FOR_SLOT;']),
 o('27-bell-without-the-host',[QA,'        hostAway(c, rows);\n','']),
 o('33-any-state-is-sent-again',[O+'factory/RunCancels.java',"' AND e.state = 'pending'\"","'\""]),
 o('35-pass-does-not-end-waits',[OW+'FactoryQueue.java','        hostWait.pass(found);\n','']),
 o('41-build-that-names-itself-goes-back',[WM,'!isAboutItself && ','']),
 o('42-never-ran-keeps-its-wait',[QR,'",waits_for_host_since=NULL,given_back_at=NULL"','""']),
 o('43-run-does-not-say-why',[HW,"        try (PreparedStatement ps = c.prepareStatement(\"UPDATE factory_run SET failure_detail = ?\"\n                + \" WHERE run_id = ? AND status = 'failed' AND failure_cause = 'DISPATCH_FAILED'\")) {\n            ps.setString(1, NOT_STARTED);\n            ps.setString(2, build.runId());\n            ps.executeUpdate();\n        }\n",'']),
 o('44-verify-off-ends-nothing',[HW,'        WorkItemTransitions.Outcome outcome = asked != null ? asked : transitions.complete(build.itemId(), nothingBought);\n','        if (asked == null) {\n            return;\n        }\n        WorkItemTransitions.Outcome outcome = asked;\n']),
 o('45-bell-without-the-delivery',[OW+'WorkAttentionRows.java','deliveriesThatWait(c,rows,WorkDeliveryHosts.REASON,new','if(false)deliveriesThatWait(c,rows,WorkDeliveryHosts.REASON,new']),
 o('46-bell-without-builds',[QA,"SELECT EXISTS (SELECT 1 FROM work_run_effect WHERE state = 'pending'\"\n            + \" AND waits_for_host_since IS NOT NULL) OR EXISTS (SELECT 1 FROM work_verify_effect","SELECT EXISTS (SELECT 1 FROM work_verify_effect"]),
],
three:[
 r('28-end-that-is-not-sent',[HP,' AND ready_sent_at IS NOT NULL','']),
 r('29-guest-is-named',[HP,MADE,'']),
 r('30-stored-on-disk-is-of-the-arm',[HP,'!tell(build, host.id())','!tell(build, host.placeOf(build.isStored()))']),
 r('31-build-of-another-host-is-named',[HP,'unit != null && '+MADE,'']),
 r('32-sweep-is-not-scheduled',[HP,'    @Scheduled(every = "'+'$'+'{spire.run.held-retention-sweep}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,\n            skipExecutionIf = Scheduled.ApplicationNotRunning.class)\n','']),
 r('36-stored-is-not-told',[HP,'if (tellOfTheStored(builds)) {','if (true) {']),
 r('37-own-name-is-never-told',[HP,'AND NOT release_pending ORDER BY','AND NOT release_pending AND held_on<>? ORDER BY'],[HP,'            ps.setString(2, host.arm());\n','            ps.setString(2, host.arm());\n            ps.setString(3, host.id());\n']),
 r('38-other-name-is-told-once',[HP,'!build.isOfThisHost() || ','']),
 r('39-broker-is-not-heard',[HP,'        if (!results.report(new RunWorkHeldElsewhere(build.runId(), attempt, build.runId(), place, null))) {\n            return false;\n        }\n','        results.report(new RunWorkHeldElsewhere(build.runId(), attempt, build.runId(), place, null));\n']),
 r('40-stored-is-of-each-host',[HP,'build.isStored() && build.isDropped() && host','build.isStored() && host']),
],
four:[
 c('34-host-wait-is-not-checked',['deploy/helm/spire/templates/orchestrator.yaml','{{- if not (regexMatch "^[1-9][0-9]*[smh]$" (toString $hostWait)) }}','{{- if false }}']),
 u('47-reason-stays-run-failed',[UI+'VerifyResult.tsx',"return newest?.reason === 'host_away' ? newest.reason : reason;",'return reason;']),
 u('48-oldest-build-says-it',[UI+'VerifyResult.tsx','.at(-1)','.at(0)']),
]};

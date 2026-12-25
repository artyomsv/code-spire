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
const PLACE='return build.isOfThisHost() ? host.placeOf(build.isStored()) : host.id();';
const MADE='HeldHosts.isMadeHere(runtime, unit, build.isStored()) && ';
const p=b(t('spire-orchestrator','WorkMisplacedIT'));
export const G={
three:[
 r('28-end-that-is-not-sent',[HP,' AND ready_sent_at IS NOT NULL','']),
 r('29-guest-is-named',[HP,MADE,'']),
 r('30a-disk-place-by-the-store',[HP,PLACE,'return host.placeOf(build.isStored());']),
 r('30b-disk-place-is-this-host',[HP,PLACE,'return host.id();']),
 r('31-build-of-another-host-is-named',[HP,'unit != null && '+MADE,'']),
 r('32-sweep-is-not-scheduled',[HP,'    @Scheduled(every = "'+'$'+'{spire.run.held-retention-sweep}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,\n            skipExecutionIf = Scheduled.ApplicationNotRunning.class)\n','']),
 r('36-stored-is-not-told',[HP,'if (tellOfTheStored(builds)) {','if (true) {']),
 r('37-own-name-is-never-told',[HP,'AND NOT release_pending ORDER BY','AND NOT release_pending AND held_on<>? ORDER BY'],[HP,'            ps.setString(2, host.arm());\n','            ps.setString(2, host.arm());\n            ps.setString(3, host.id());\n']),
 r('38-other-name-is-told-once',[HP,'!build.isOfThisHost() || ','']),
 r('39-broker-is-not-heard',[HP,'        if (!results.report(new RunWorkHeldElsewhere(build.runId(), attempt, build.runId(), place, null))) {\n            return false;\n        }\n','        results.report(new RunWorkHeldElsewhere(build.runId(), attempt, build.runId(), place, null));\n']),
 r('40-stored-is-of-each-host',[HP,'build.isStored() && build.isDropped() && host','build.isStored() && host']),
],
two:[
 p('4.22a-keeps-expires_at',[WM,' expires_at = NULL,','']),
 p('4.22b-keeps-sent_at',[WM,' sent_at = NULL,','']),
 p('4.22c-keeps-sent_limit_seconds',[WM,' sent_limit_seconds = NULL,','']),
 p('4.22d-keeps-dispatched_to',[WM,' dispatched_to = NULL,','']),
 p('4.22e-keeps-dispatched_partition',[WM,', dispatched_partition = NULL"','"']),
 p('4.22f-keeps-the-reason',[WM,"SET state = 'pending', reason = NULL, given_back_at","SET state = 'pending', given_back_at"]),
],
};

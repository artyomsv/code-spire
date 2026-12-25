const W='spire-run-worker/src/main/java/dev/codespire/runworker/',D='spire-runtime-docker/src/main/java/dev/codespire/runtime/docker/';
const pick=(m,...t)=>`:${m}:test --rerun `+t.map(x=>'--tests *.'+x).join(' ');
const near=pick('spire-run-worker','TwoHostsRowsTest','HeldHostsTest','HeldRetentionTest','HeldObjectsTest','RunHostTest','RefusedBeforeTheChannelsTest','OtherArmTest','WorkRunStoreRetentionTest','WorkRunStoreTest','WorkerRuntimesTest','UnfinishedWorkTest');
const daemon=pick('spire-runtime-docker','DaemonIdTest','DockerRunRuntimeIT.theDaemonNamesItself');
const b=(id,...edits)=>({id,tests:near,edits}),d=(id,...edits)=>({id,tests:daemon,edits});
const REL=W+'HeldReleases.java',S=W+'WorkRunStore.java',REM=W+'HeldRemovals.java',RET=W+'HeldRetention.java',DISK=W+'HeldDisks.java',H=W+'HeldHosts.java',R=W+'RunHost.java',RT=W+'WorkerRuntimes.java',ID=D+'DaemonId.java';
const GONE='HeldHosts.MAY_BE_RECORDED_GONE',ANY='"(true OR " + HeldHosts.MAY_BE_RECORDED_GONE + ")"',HERE='"(true OR " + HeldHosts.IS_HERE + ")"';
const EXISTS='NOT EXISTS (SELECT 1 FROM runworker.work_run o WHERE o.held_by=? AND o.held_on<>?)';
export const G={
one:[
 b('1-due-any-host',[REL,GONE+' + " AND " + NOTHING_STARTS_FROM_IT + """',ANY+' + " AND " + NOTHING_STARTS_FROM_IT + """']),
 b('2-stillDue-any-host',[REL,GONE+' + " AND " + NOTHING_STARTS_FROM_IT)) {',ANY+' + " AND " + NOTHING_STARTS_FROM_IT)) {']),
 b('3-released-any-host',[S,'+'+GONE+',runId,','+'+ANY+',runId,']),
 b('4-awaitingRelease-any-host',[S,'WHERE release_pending AND "+'+GONE+'+"','WHERE release_pending AND "+'+ANY+'+"']),
 b('5-retired-ignores-released',[REM,'if (worker.store.released(id)) {\n            worker.leases.release(id);\n            LiveSecrets','worker.store.released(id);\n        if (true) {\n            worker.leases.release(id);\n            LiveSecrets']),
 b('6-published-ignores-released',[REM,'if (worker.store.released(id)) {\n            worker.leases.release(id);\n        }','worker.store.released(id);\n        if (true) {\n            worker.leases.release(id);\n        }']),
 b('7-retention-ignores-released',[RET,'if (!store.released(id)) {','store.released(id);\n            if (false) {']),
 b('8-disks-owed-any-host',[DISK,'.formatted(OWED, HeldHosts.IS_HERE)','.formatted(OWED, '+HERE+')']),
 b('9-disks-isOwed-any-host',[DISK,'OWED + " AND " + HeldHosts.IS_HERE','OWED + " AND " + '+HERE]),
 b('10-dropped-disk-never-gone',[H,'(handoff_dropped_at IS NOT NULL AND held_by=?))"','(handoff_dropped_at IS NOT NULL AND held_by=? AND false))"']),
],
two:[
 b('11-armOfDropped-for-every-arm',[R,' && !publication.unitOutlivesItsWork()','']),
 b('12-abandoned-any-host',[W+'HeldBuildRows.java','NOBODY_ENDS_IT, HeldHosts.IS_HERE);','NOBODY_ENDS_IT, '+HERE+');']),
 b('13-own-host-is-not-here',[H,'"(held_on=? OR','"(held_on=? AND false OR']),
 b('14-claim-names-no-host',[S,'insert.setString(6, host.id());','insert.setString(6, null);']),
 b('15-armOfUnnamed-with-lane-off',[R,'return takesBuilds() ? arm() : null;','return arm();']),
 b('16-nameAll-beside-another-host',[H,'AND '+EXISTS,'AND (true OR '+EXISTS+')']),
 b('17-nameAll-with-lane-off',[H,'(host.takesBuilds() ? nameAll(c) : 0)','nameAll(c)']),
 b('18-no-nameListed',[H,' + nameListed(c)','']),
 b('19-any-unit-is-made-here',[H,'|| publication.checkpointReadable(unit)','|| true']),
 b('20-sweep-names-nothing',[RET,'        hosts.nameOldRows(); // An older worker may have claimed a build after this one started.\n','']),
],
three:[
 b('21-naming-failure-is-thrown',[H,'            LOG.warn("the builds of an older run worker could not be given a host;','            if (true) throw new IllegalStateException(failure);\n            LOG.warn("the builds of an older run worker could not be given a host;']),
 b('22-warns-although-one-is-here',[H,'!others.contains(host.id())','true']),
 b('23-warns-with-lane-off',[H,'        if (!host.takesBuilds()) {\n            return;\n        }\n','']),
 b('24-released-builds-count-as-open',[H,"WHERE held_by=? AND released_at IS NULL AND NOT (state='finished'","WHERE held_by=? AND NOT (state='finished'"]),
 b('25-unknown-instead-of-refusal',[R,`.orElseThrow(() -> new IllegalStateException("The runtime of this worker (" + arm() + ") did not name its host."
                        + " Set " + VARIABLE + " to a name of this host that no other host has."));`,'.orElse("unknown");']),
 b('26-any-name-is-valid',[R,'if (!HostPlace.isValid(host)) {','if (false) {']),
 b('27-setting-is-ignored',[R,'setting.map(String::strip).filter(text -> !text.isEmpty()).or(() -> runtimes.hostId(runtime))','runtimes.hostId(runtime)']),
 b('28-no-priority',[R,'@Observes @Priority(WorkerDrain.BEFORE_THE_CHANNELS) StartupEvent','@Observes StartupEvent']),
 b('32-cluster-has-no-host',[RT,'case KubernetesRunRuntime cluster -> Optional.of(cluster.config().namespace());','case KubernetesRunRuntime cluster -> Optional.empty();']),
 b('33-docker-has-no-host',[RT,'case DockerRunRuntime docker -> docker.daemonId();','case DockerRunRuntime docker -> Optional.empty();']),
],
four:[
 d('29-id-is-not-compared',[ID,'first.isEmpty() || first.equals(answer(question, limit))','true']),
 d('30-no-time-limit',[ID,'asked.get(limit.toMillis(), TimeUnit.MILLISECONDS)','asked.get()'],[ID,`        } catch (TimeoutException silent) {
            asked.cancel(true);
            LOG.log(System.Logger.Level.WARNING, "the daemon did not say its id within " + limit);
`,'']),
 d('31-daemon-id-is-fixed',[D+'DockerRunRuntime.java','client.infoCmd().exec().getId()','"TEST-fixed"']),
 {id:'34-chart-host-id-is-empty',tests:'bash ./deploy/helm/spire/tests/render.sh',expect:"SPIRE_RUN_HOST_ID is ''",
  edits:[['deploy/helm/spire/templates/run-worker.yaml','value: {{ .Values.runWorker.hostId | default "" | quote }}','value: ""']]},
]};

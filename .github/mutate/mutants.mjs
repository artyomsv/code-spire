const W='spire-run-worker/src/main/java/dev/codespire/runworker/',D='spire-runtime-docker/src/main/java/dev/codespire/runtime/docker/';
const pick=(m,...t)=>`:${m}:test --rerun `+t.map(x=>'--tests *.'+x).join(' ');
const near=pick('spire-run-worker','TwoHostsRowsTest','HeldHostsTest','HeldRetentionTest','HeldObjectsTest','RunHostTest','RefusedBeforeTheChannelsTest','OtherArmTest','WorkRunStoreRetentionTest','WorkRunStoreTest','WorkerRuntimesTest','UnfinishedWorkTest');
const daemon=pick('spire-runtime-docker','DaemonIdTest','DockerRunRuntimeIT.theDaemonNamesItself');
const b=(id,...edits)=>({id,tests:near,edits}),d=(id,...edits)=>({id,tests:daemon,edits});
const REL=W+'HeldReleases.java',S=W+'WorkRunStore.java',REM=W+'HeldRemovals.java',RET=W+'HeldRetention.java',DISK=W+'HeldDisks.java',H=W+'HeldHosts.java',R=W+'RunHost.java',RT=W+'WorkerRuntimes.java',ID=D+'DaemonId.java';
const GONE='HeldHosts.MAY_BE_RECORDED_GONE',ANY='"(true OR " + HeldHosts.MAY_BE_RECORDED_GONE + ")"',HERE='"(true OR " + HeldHosts.IS_HERE + ")"';
const EXISTS='NOT EXISTS (SELECT 1 FROM runworker.work_run o WHERE o.held_by=? AND o.held_on<>?)';
const slots=(id,f)=>({id,tests:'bash ./deploy/compose-slots.sh',expect:'TEST-host',edits:[[f,'      SPIRE_RUN_HOST_ID: ${SPIRE_RUN_HOST_ID:-}\n','']]});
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
 b('35-start-names-nothing',[H,'        nameOldRows();\n        warnAboutAnotherName();\n','        warnAboutAnotherName();\n']),
 b('36-start-warns-nothing',[H,'        nameOldRows();\n        warnAboutAnotherName();\n','        nameOldRows();\n']),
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
 b('37-same-priority-as-the-host',[H,'AFTER_THE_HOST = WorkerDrain.BEFORE_THE_CHANNELS + 1;','AFTER_THE_HOST = WorkerDrain.BEFORE_THE_CHANNELS;']),
 b('38-nameAll-asks-every-arm',[H,'WHERE o.held_by=? AND o.held_on<>?','WHERE (true OR o.held_by=?) AND o.held_on<>?']),
],
three:[
 b('21-naming-failure-is-thrown',[H,'            LOG.warn("the builds of an older run worker could not be given a host;','            if (true) throw new IllegalStateException(failure);\n            LOG.warn("the builds of an older run worker could not be given a host;']),
 b('22-warns-although-one-is-here',[H,'!others.contains(host.id())','true']),
 b('23-warns-with-lane-off',[H,'        if (!host.takesBuilds()) {\n            return;\n        }\n','']),
 b('24-released-builds-count-as-open',[H,"WHERE held_by=? AND released_at IS NULL AND NOT (state='finished'","WHERE held_by=? AND NOT (state='finished'"]),
 b('25-unknown-instead-of-refusal',[R,`.orElseThrow(() -> new IllegalStateException("The runtime of this worker (" + arm() + ") did not name its host."
                        + " A log line before this one says why. If the runtime was down or slow, start the worker again when it"
                        + " answers. Only when it can never give a fixed id, set " + VARIABLE + " to a name of this host that no"
                        + " other host has."));`,'.orElse("unknown");']),
 b('26-any-name-is-valid',[R,'if (!HostPlace.isValid(host)) {','if (false) {']),
 b('27-setting-is-ignored',[R,'setting.map(String::strip).filter(text -> !text.isEmpty()).or(() -> runtimes.hostId(runtime))','runtimes.hostId(runtime)']),
 b('28-no-priority',[R,'@Observes @Priority(WorkerDrain.BEFORE_THE_CHANNELS) StartupEvent','@Observes StartupEvent']),
 b('32-cluster-has-no-host',[RT,'case KubernetesRunRuntime cluster -> Optional.of(cluster.config().namespace());','case KubernetesRunRuntime cluster -> Optional.empty();']),
 b('33-docker-has-no-host',[RT,'case DockerRunRuntime docker -> docker.daemonId();','case DockerRunRuntime docker -> Optional.empty();']),
 b('39-build-without-unit-counts-as-open',[H," AND NOT (state='finished' AND unit_spec IS NULL)",'']),
 b('40-row-without-host-is-another-host',[H,'COALESCE(held_on,?)','COALESCE(held_on,left(?,0))']),
 b('42-refusal-without-the-slow-runtime',[R,`If the runtime was down or slow, start the worker again when it"
                        + " answers. Only when`,'Only when']),
],
four:[
 d('29-id-is-not-compared',[ID,'second.isPresent() && !second.equals(first)','false']),
 d('30-no-time-limit',[ID,'asked.get(limit.toMillis(), TimeUnit.MILLISECONDS)','asked.get()'],[ID,`        } catch (TimeoutException silent) {
            asked.cancel(true);
            LOG.log(System.Logger.Level.WARNING, "the daemon did not say its id within " + limit);
`,'']),
 d('31-daemon-id-is-fixed',[D+'DockerRunRuntime.java','client.infoCmd().exec().getId()','"TEST-fixed"']),
 d('41-no-answer-is-another-id',[ID,'second.isPresent() && !second.equals(first)','!second.equals(first)']),
 slots('43a-compose-drops-the-host','deploy/compose.yml'),slots('43b-ghcr-compose-drops-the-host','deploy/compose.ghcr.yml'),
 {id:'34-chart-host-id-is-empty',tests:'bash ./deploy/helm/spire/tests/render.sh',expect:"SPIRE_RUN_HOST_ID is ''",
  edits:[['deploy/helm/spire/templates/run-worker.yaml','value: {{ .Values.runWorker.hostId | default "" | quote }}','value: ""']]},
]};

const WANT={"1":["TwoHostsRowsTest.anotherHostIsNeverGivenAFinishedBuild"],"2":["TwoHostsRowsTest.anotherHostIsNeverGivenAFinishedBuild"],"3":["TwoHostsRowsTest.anotherHostIsNeverGivenAFinishedBuild"],"4":["TwoHostsRowsTest.anotherHostDoesNotRecordARetiredOrAPublishedBuildAsRemoved"],"5":["TwoHostsRowsTest.anotherHostDoesNotRecordARetiredOrAPublishedBuildAsRemoved"],"6":[],"7":["HeldRetentionTest.aUnitThisWorkerCannotSeeIsNeitherRemovedNorRecorded"],"8":["TwoHostsRowsTest.anotherHostNeverRecordsADroppedDisk"],"9":["TwoHostsRowsTest.anotherHostNeverRecordsADroppedDisk"],"10":["TwoHostsRowsTest.anyDockerHostClosesABuildWhoseDiskIsDropped"],"11":["TwoHostsRowsTest.anotherNamespaceNeverClosesABuildWhoseAnchorStays"],"12":["TwoHostsRowsTest.aBuildOfAnotherHostIsAbandonedAfterTwoHoursAndNotAtOnce"],"13":["TwoHostsRowsTest.twoWorkersOfOneHostStillReplaceEachOther"],"14":["TwoHostsRowsTest.aClaimNamesTheHostOfTheWorker"],"15":["TwoHostsRowsTest.aRowWithoutAHostBelongsToTheHostsOfItsArmThatBuild"],"16":["HeldHostsTest.aSecondHostNamesNothing"],"17":["HeldHostsTest.aHostWithItsLaneOffLeavesARowWithoutAHost","aHostWithItsLaneOffNamesOnlyWhatItHas"],"18":["HeldHostsTest.aHostWithItsLaneOffNamesOnlyWhatItHas","aRowWrittenAfterARollbackIsNamedByTheHostThatHasItsUnit"],"19":["HeldHostsTest.aPublisherOfAStoredBuildDoesNotSayWhereTheBuildWasMade"],"20":["HeldHostsTest.aRowWrittenAfterARollbackIsNamedByTheHostThatHasItsUnit"],"21":["HeldHostsTest.aRuntimeThatIsAwayDoesNotStopTheStart"],"22":["HeldHostsTest.oneOpenBuildOfThisHostIsEnoughToSayNothing"],"23":["HeldHostsTest.warnsWhenEveryOpenRowNamesAnotherHost"],"24":["HeldHostsTest.warnsWhenEveryOpenRowNamesAnotherHost"],"25":["RunHostTest.refusesToStartWithoutAnId"],"26":["RunHostTest.refusesANameWithOtherSigns"],"27":["RunHostTest.theSettingReplacesTheMeasuredName"],"28":[],"29":["DaemonIdTest.anIdThatChangesBetweenTwoQuestionsIsNoId"],"30":["DaemonIdTest.aDaemonThatIsSilentIsNotWaitedForForEver"],"31":["DockerRunRuntimeIT.theDaemonNamesItself"],"32":["WorkerRuntimesTest.theHostOfTheClusterArmIsItsRunNamespace"],"33":["WorkerRuntimesTest.theHostOfTheDockerArmIsWhatItsDaemonSays"],"34":[],"35":["HeldHostsTest.theStartNamesTheOldRows"],"36":["HeldHostsTest.theStartWarnsAboutAnotherName"],"37":["HeldHostsTest.theStartComesAfterTheHostHasItsNameAndBeforeTheChannels"],"38":["HeldHostsTest.namesTheOldRowsOfItsArm"],"39":["HeldHostsTest.aBuildThatNeverHadAUnitGivesNoWarning"],"40":["HeldHostsTest.anOpenBuildWithoutAHostGivesNoWarning"],"41":["DaemonIdTest.aSecondQuestionThatFailsIsNotCalledAnotherId"],"42":["RunHostTest.refusesToStartWithoutAnId"],"43":[]};
for(const l of Object.values(G))for(const x of l)x.expect??=WANT[x.id.match(/^\d+/)[0]];
for(const l of Object.values(G))for(const x of l){if(x.id[0]==='6')x.expect=['TwoHostsRowsTest.anotherHostDoesNotRecordARetiredOrAPublishedBuildAsRemoved'];if(x.id.startsWith('28-'))x.expect=['RefusedBeforeTheChannelsTest'];}

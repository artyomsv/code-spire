const W='spire-run-worker/src/main/java/dev/codespire/runworker/';
const near=':spire-run-worker:test --rerun '+['TwoHosts*Test','HeldBuildUsersTest','OtherArmTest','LaneOffCheckTest','HeldHostsTest','RenamedHostTest','HeartbeatLivenessTest','UnfinishedWorkTest','HeldPublicationRowTest','HeldBuildPublicationTest','TwoWorkers*Test'].map(x=>'--tests *.'+x).join(' ');
const b=(id,...edits)=>({id,tests:near,edits});
const V=W+'WorkVerifyStore.java',C=W+'WorkPublicationClaims.java',G_=W+'GuestRows.java',GU=W+'GuestUnits.java',H=W+'HeldBuildRows.java',U=W+'HeldBuildUsers.java',UW=W+'UnfinishedWork.java',P=W+'PublicationPlaces.java',L=W+'LostPublication.java',HH=W+'HeldHosts.java',HL=W+'HeartbeatLiveness.java';
const FORGET='return isRemovable(c, guest) && removal.test(guest) && isForgotten(c, guest);';
const HELD='" + HeldBuildRows.CHECKED_BUILD_HELD_BY + "';
const PARAMS='host.id(), host.arm(), stale, asking.leases.ownerId(), host.id(), host.armOfDropped(), stale, stale}';
const b27=[[H,'"((COALESCE(published_on=?,held_by=?) AND ("','"((held_by=? AND ("'],[H,PARAMS,PARAMS.replace('host.id(), ','')]];
const b28=[UW,`            LostPublication lost = new LostPublication(worker);
            if (lost.isOf(held)) {
                if (worker.liveness.isSteadyFor(Duration.ofSeconds(worker.staleAfterSeconds))) {
                    lost.end(held, horizon);
                }
                return; // Before any look for a unit: this host has none, and finding none says nothing.
            }
`,''];
const MARK='boolean mayHavePushed = worker.places.of(held.permit()).filter(PublicationPlaces.Chosen::isStarted).isPresent();';
const HELD_ON="Stream.of(\"UPDATE runworker.work_run SET held_on='%1$s' WHERE held_on='%2$s';\",\n                        ";
const PUBLISHED_ON="                        \"UPDATE runworker.work_run SET published_on='%1$s' WHERE published_on='%2$s';\",\n";
const RAN_ON="                        \"UPDATE runworker.work_verify SET ran_on='%1$s' WHERE ran_on='%2$s';\",\n";
const CONFLICT="+ \" WHERE host='%2$s' ON CONFLICT DO NOTHING;\"";
const INSERT="                        \"INSERT INTO runworker.work_guest(host,run_id) SELECT '%1$s',run_id FROM runworker.work_guest\"\n                                "+CONFLICT+",\n";
const DELETE=CONFLICT+",\n                        \"DELETE FROM runworker.work_guest WHERE host='%2$s';\")";
const ON_DISK='        if (guest.isOnADisk() && publication.checkpointReadable(unit)) {\n            return false;\n        }\n';
const ASK='            publication.publicationHeld(unit);\n';
const USE_P="            SELECT published_on FROM runworker.work_run\n                WHERE held_by=? AND state='publishing' AND published_on IS NOT NULL\n";
const USE_V="            UNION SELECT v.ran_on FROM runworker.work_verify v JOIN runworker.work_run r ON r.run_id=v.run_id\n                WHERE r.held_by=? AND v.cleaned_at IS NULL AND v.ran_on IS NOT NULL\n";
const USE_G="            UNION SELECT g.host FROM runworker.work_guest g JOIN runworker.work_run r ON r.run_id=g.run_id\n                WHERE r.held_by=?\n";
const ARMS=[HH,'host.arm(), host.arm(), host.arm()','host.arm(), host.arm()'];
export const G={
one:[
 b('1-check-expects-no-guest',[V,'        GuestRows.expect(c, host, command.runId());\n','']),
 b('2-check-names-no-host',[V,'insert.setString(5, host.id());','insert.setString(5, null);']),
 b('3-permit-expects-no-guest',[C,'        GuestRows.expect(c, host, request.runId());\n','']),
 b('4-permit-names-no-host',[C,'ps.setString(4, host.id());','ps.setString(4, null);']),
 b('5-guest-without-a-store',[G_,'run_id=? AND stored_at IS NOT NULL AND held_by=?','run_id=? AND held_by=?']),
 b('6-guest-on-every-arm',[G_,'ps.setString(3, host.armOfDropped());','ps.setString(3, host.arm());']),
 b('7-no-guest-on-the-own-host',[G_,'stored_at IS NOT NULL AND held_by=?','stored_at IS NOT NULL AND held_by=? AND held_on<>?'],[G_,'ps.setString(3, host.armOfDropped());','ps.setString(3, host.armOfDropped());\n            ps.setString(4, host.id());']),
 b('8-removable-while-publishing',[G_," AND r.state<>'publishing'",'']),
 b('10-removable-with-its-disk',[G_,'            AND NOT (COALESCE(r.held_on,g.host)=g.host AND %s)\n',''],[G_,'.formatted(IS_ON_A_DISK, ','.formatted(']),
 b('11-released-is-not-asked',[G_,' AND r.released_at IS NULL)',')']),
 b('12-removable-while-checked',[G_,`            AND NOT EXISTS (SELECT 1 FROM runworker.work_verify v
                WHERE v.run_id=g.run_id AND v.state='running' AND (COALESCE(v.ran_on,g.host)=g.host OR NOT (%s)))
`,'            AND CAST(? AS double precision) IS NOT NULL\n']),
 b('13-removes-without-the-lock',[G_,'BuildTransaction.underTheLock(dataSource, guest.runId(), c -> {','BuildTransaction.committed(dataSource, c -> {']),
 b('14-forgets-before-the-removal',[G_,FORGET,`if (!isRemovable(c, guest)) {
                    return false;
                }
                try (Connection own = dataSource.getConnection()) {
                    isForgotten(own, guest);
                }
                return removal.test(guest);`]),
 b('15-removes-without-asking-again',[G_,FORGET,'return removal.test(guest) && isForgotten(c, guest);']),
],
two:[
 b('16-removes-in-a-stop',[GU,'isOver || worker.registry.isStopping() || ','isOver || ']),
 b('17-removes-what-a-thread-has',[GU,'if (worker.registry.isExecuting(guest.runId())) {','if (false) {']),
 b('18-recovery-removes-no-guest',[W+'WorkRunWorker.java','        removals.guests();\n','']),
 b('19-owed-checks-of-every-host',[H,'                    AND (ran_on IS NULL OR ran_on=?) ORDER BY created_at\n','                    ORDER BY created_at\n'],[H,'            ps.setString(1, heldRunId);\n            ps.setString(2, host.id());\n','            ps.setString(1, heldRunId);\n']),
 b('20-owed-checks-need-a-host',[H,'(ran_on IS NULL OR ran_on=?)','ran_on=?']),
 b('21-cleaned-ignores-the-host',[U,'COALESCE(v.ran_on=?,NOT EXISTS (','NOT EXISTS ('],[U,'r.held_by<>?))','r.held_by<>?)'],[U,'            ps.setString(2, host.id());\n            ps.setString(3, runtime.type().name());\n','            ps.setString(2, runtime.type().name());\n']),
 b('22-cleaned-ignores-the-arm',[U,`COALESCE(v.ran_on=?,NOT EXISTS (
                        SELECT 1 FROM runworker.work_run r WHERE r.run_id=v.run_id AND r.held_by<>?))`,'COALESCE(v.ran_on=?,true)'],[U,'            ps.setString(3, runtime.type().name());\n','']),
 b('23-endable-ignores-the-host',[V,`COALESCE(ran_on=?,${HELD}=?,true)`,`COALESCE(${HELD}=?,true)`],[V,'leases.ownerId(), (double) staleAfterSeconds, host.id(), arm.name()','leases.ownerId(), (double) staleAfterSeconds, arm.name()']),
 b('24-endable-ignores-the-arm',[V,`COALESCE(ran_on=?,${HELD}=?,true)`,'COALESCE(ran_on=?,true)'],[V,'leases.ownerId(), (double) staleAfterSeconds, host.id(), arm.name()','leases.ownerId(), (double) staleAfterSeconds, host.id()']),
 b('25-leftByAll-ignores-the-host',[V,`COALESCE(ran_on=?,${HELD}=?)"`,`${HELD}=?"`],[V,'NOBODY_ENDS_IT, host.id(), arm.name()','NOBODY_ENDS_IT, arm.name()']),
 b('26-leftByAll-ignores-the-arm',[V,`COALESCE(ran_on=?,${HELD}=?)"`,'COALESCE(ran_on=?,true)"'],[V,'NOBODY_ENDS_IT, host.id(), arm.name()','NOBODY_ENDS_IT, host.id()']),
 b('27-settles-by-the-arm-alone',...b27),
 b('27+28-both',...b27,b28),
 b('28-no-lost-publication',b28),
],
three:[
 b('29-no-other-host-in-the-list',[H,`
                OR (published_on<>? AND held_by=? AND
            """ + LONG_SILENT + "))\\n";`,`
                )
            """;`],[H,PARAMS,'host.id(), host.arm(), stale, asking.leases.ownerId()}']),
 b('30-every-arm-ends-a-lost-one',[H,'host.armOfDropped(), stale, stale}','host.arm(), stale, stale}']),
 b('31-long-silent-ignores-the-row',[H,'(updated_at < %1$s','(%1$s IS NOT NULL']),
 b('32-long-silent-ignores-the-lease',[H,'AND NOT EXISTS (SELECT 1 FROM runworker.run_lease l WHERE l.run_id=work_run.run_id AND l.heartbeat_at >= %1$s))','AND %1$s IS NOT NULL)']),
 b('33-end-does-not-ask-the-silence',[P,`final_result IS NULL AND
                """ + HeldBuildRows.LONG_SILENT + (claimed`,`final_result IS NULL
                """ + (claimed`],[P,'                    ps.setTimestamp(6, Timestamp.from(staleBefore));\n                    ps.setTimestamp(7, Timestamp.from(staleBefore));\n','']),
 b('34-end-does-not-ask-the-mark',[P,'(claimed.mayHavePushed() ? "" : " AND publisher_started_at IS NULL")','""']),
 b('35-end-without-the-lock',[P,'BuildTransaction.underTheLock(dataSource, permit.runId(), c -> {\n                try (PreparedStatement ps = c.prepareStatement(sql)) {\n                    ps.setBytes(1, result);','BuildTransaction.committed(dataSource, c -> {\n                try (PreparedStatement ps = c.prepareStatement(sql)) {\n                    ps.setBytes(1, result);']),
 b('36-never-may-have-pushed',[L,MARK,'boolean mayHavePushed = false;']),
 b('37-always-may-have-pushed',[L,MARK,'boolean mayHavePushed = true;']),
 b('38a-renaming-without-held_on',[HH,HELD_ON,'Stream.of(']),
 b('38b-renaming-without-published_on',[HH,PUBLISHED_ON,'']),
 b('38c-renaming-without-ran_on',[HH,RAN_ON,'']),
 b('38d-renaming-without-the-insert',[HH,INSERT,'']),
 b('38e-renaming-without-the-delete',[HH,DELETE,CONFLICT+')']),
],
four:[
 b('39-removes-the-build-on-this-disk',[GU,ON_DISK,'']),
 b('40-asks-for-a-disk-that-is-dropped',[GU,'guest.isOnADisk() && ','']),
 b('41-forgets-without-a-removal',[G_,'removal.test(guest)','(removal.test(guest) || true)']),
 b('42a-no-question-before-the-lock',[GU,ASK,'']),
 b('42b-question-under-the-lock',[GU,ASK,''],[GU,'        if (guest.isOnADisk()','        publication.publicationHeld(unit);\n        if (guest.isOnADisk()']),
 b('43-publication-of-another-name-is-nothing',[G_,"r.state<>'publishing'","(r.state<>'publishing' OR r.published_on<>g.host)"]),
 b('44-check-of-another-name-is-nothing',[G_,'OR NOT (%s)))','OR NOT (%s OR true)))']),
 b('45-silent-check-counts-for-ever',[G_,'OR NOT (%s)))','OR NOT (%s AND false)))']),
 b('46-check-without-a-host-is-nothing',[G_,'COALESCE(v.ran_on,g.host)=g.host','v.ran_on=g.host']),
 b('47-pass-has-no-end',[GU,'isOver || worker','worker']),
],
five:[
 b('48-pass-goes-on-after-a-refusal',[GU,'tries again", guest.runId());\n            return false;','tries again", guest.runId());\n            return true;']),
 b('49a-guest-row-by-an-update',[HH,INSERT,''],[HH,"\"DELETE FROM runworker.work_guest WHERE host='%2$s';\"","\"UPDATE runworker.work_guest SET host='%1$s' WHERE host='%2$s';\""]),
 b('49b-insert-without-on-conflict',[HH," ON CONFLICT DO NOTHING;",';']),
 b('50-guest-row-ends-the-warning',[HH,'if (builders.contains(host.id())) {','if (builders.contains(host.id())\n                    || hosts("SELECT host FROM runworker.work_guest").contains(host.id())) {']),
 b('51a-uses-without-publications',[HH,USE_P+'            UNION SELECT v.ran_on','            SELECT v.ran_on'],ARMS),
 b('51b-uses-without-checks',[HH,USE_V,''],ARMS),
 b('51c-uses-without-guests',[HH,USE_G,''],ARMS),
 b('52-lost-although-just-back',[UW,'if (worker.liveness.isSteadyFor(Duration.ofSeconds(worker.staleAfterSeconds))) {','if (true) {']),
 b('53-gap-keeps-the-steady-time',[HL,' || overLimit(Duration.between(before, now))','']),
 b('54-every-heartbeat-starts-again',[HL,'if (before == null || steadySince.get() == null || overLimit(Duration.between(before, now))) {','if (true) {']),
]};

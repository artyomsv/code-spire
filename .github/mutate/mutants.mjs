const W='spire-run-worker/src/main/java/dev/codespire/runworker/';
const near=':spire-run-worker:test --rerun '+['TwoHosts*Test','HeldBuildUsersTest','OtherArmTest','LaneOffCheckTest','HeldHostsTest','UnfinishedWorkTest','HeldPublicationRowTest','HeldBuildPublicationTest','TwoWorkers*Test'].map(x=>'--tests *.'+x).join(' ');
const b=(id,...edits)=>({id,tests:near,edits});
const V=W+'WorkVerifyStore.java',C=W+'WorkPublicationClaims.java',G_=W+'GuestRows.java',GU=W+'GuestUnits.java',H=W+'HeldBuildRows.java',U=W+'HeldBuildUsers.java',UW=W+'UnfinishedWork.java',P=W+'PublicationPlaces.java',L=W+'LostPublication.java',HH=W+'HeldHosts.java';
const HELD='" + HeldBuildRows.CHECKED_BUILD_HELD_BY + "';
const PARAMS='host.id(), host.arm(), stale, asking.leases.ownerId(), host.id(), host.armOfDropped(), stale, stale}';
const b27=[[H,'"((COALESCE(published_on=?,held_by=?) AND ("','"((held_by=? AND ("'],[H,PARAMS,PARAMS.replace('host.id(), ','')]];
const b28=[UW,`            LostPublication lost = new LostPublication(worker);
            if (lost.isOf(held)) {
                lost.end(held, horizon); // Before any look for a unit: this host has none, and finding none says nothing.
                return;
            }
`,''];
const MARK='boolean mayHavePushed = worker.places.of(held.permit()).filter(PublicationPlaces.Chosen::isStarted).isPresent();';
export const G={
one:[
 b('1-check-expects-no-guest',[V,'        GuestRows.expect(c, host, command.runId());\n','']),
 b('2-check-names-no-host',[V,'insert.setString(5, host.id());','insert.setString(5, null);']),
 b('3-permit-expects-no-guest',[C,'        GuestRows.expect(c, host, request.runId());\n','']),
 b('4-permit-names-no-host',[C,'ps.setString(4, host.id());','ps.setString(4, null);']),
 b('5-guest-without-a-store',[G_,'run_id=? AND stored_at IS NOT NULL AND held_by=?','run_id=? AND held_by=?']),
 b('6-guest-on-every-arm',[G_,'ps.setString(3, host.armOfDropped());','ps.setString(3, host.arm());']),
 b('7-no-guest-on-the-own-host',[G_,'stored_at IS NOT NULL AND held_by=?','stored_at IS NOT NULL AND held_by=? AND held_on<>?'],[G_,'ps.setString(3, host.armOfDropped());','ps.setString(3, host.armOfDropped());\n            ps.setString(4, host.id());']),
 b('8-removable-while-publishing',[G_,"            AND NOT (r.state='publishing' AND COALESCE(r.published_on,g.host)=g.host)\n",'']),
 b('10-removable-with-its-disk',[G_,'            AND NOT (COALESCE(r.held_on,g.host)=g.host AND r.handoff_dropped_at IS NULL AND r.released_at IS NULL)\n','']),
 b('11-released-is-not-asked',[G_,' AND r.released_at IS NULL)',')']),
 b('12-removable-while-checked',[G_,`            AND NOT EXISTS (SELECT 1 FROM runworker.work_verify v
                WHERE v.run_id=g.run_id AND v.state='running' AND COALESCE(v.ran_on,g.host)=g.host)
`,'']),
 b('13-removes-without-the-lock',[G_,'BuildTransaction.underTheLock(dataSource, guest.runId(), c -> {','BuildTransaction.committed(dataSource, c -> {']),
 b('14-forgets-before-the-removal',[G_,'                removal.accept(guest);\n                return isForgotten(c, guest);\n',`                try (Connection own = dataSource.getConnection()) {
                    isForgotten(own, guest);
                }
                removal.accept(guest);
                return true;
`]),
 b('15-removes-without-asking-again',[G_,'if (!isRemovable(c, guest)) {','if (false) {']),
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
 b('38a-renaming-without-held_on',[HH,'Stream.of("work_run SET held_on", ','Stream.of(']),
 b('38b-renaming-without-published_on',[HH,'"work_run SET published_on", ','']),
 b('38c-renaming-without-ran_on',[HH,'"work_verify SET ran_on", ','']),
 b('38d-renaming-without-guest',[HH,', "work_guest SET host")',')']),
]};

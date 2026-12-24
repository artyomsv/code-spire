const O='spire-orchestrator/src/main/java/dev/codespire/orchestrator/',W='spire-run-worker/src/main/java/dev/codespire/runworker/';
const FX=O+'work/WorkReviewFixes.java',ST=O+'work/StaleManualFixes.java',RW=O+'work/WorkReviewFixRows.java',RE=O+'work/WorkReviewRecheck.java',WD=O+'work/WorkRunDispatcher.java',RC=O+'factory/RunCancels.java',RR=O+'factory/RunResource.java';
const HB=W+'HeldBuildRows.java',UC=W+'UnsentChecks.java',OR=W+'OwedResults.java',RX=W+'RunExecution.java',WR=W+'WorkRunWorker.java',VW=W+'WorkVerifyWorker.java',VS=W+'WorkVerifyStore.java',CL=W+'RunControlListener.java',LK=W+'RunLeaseKeeper.java',RG=W+'RunRegistry.java';
const t=(m,...c)=>`:${m}:test `+c.map(x=>'--tests *.'+x).join(' ');
const FIXES=t('spire-orchestrator','WorkReviewFixWithdrawalIT','WorkReviewFixLastLookIT','WorkReviewRecheckIT'),CANCELS=t('spire-orchestrator','RunCancelsTest');
const ROWS=t('spire-run-worker','DrainDuringRecoveryTest','DrainDuringCheckTest','UnstartedPublicationTest'),OWED=t('spire-run-worker','OwedResultsTest','CancelNoteTest');
const m=(id,tests,...edits)=>({id,tests,edits});
export const G={
look:[
 m('last-look-never-waits',FIXES,[ST,'return isWorking ? LastLook.WAITS : isPushed','return isPushed']),
 m('last-look-never-hands-over',FIXES,[ST,'isPushed ? LastLook.HANDED_OVER : LastLook.MAY_GO','LastLook.MAY_GO']),
 m('push-of-a-failed-run-is-not-seen',FIXES,[ST,`bool_or(r.pushed_ref IS NOT NULL"\n                + " OR r.failure_facts LIKE '%\\"pushed\\":true%')`,'bool_or(r.pushed_ref IS NOT NULL)']),
 m('older-cancels-count-for-this-batch',FIXES,[ST,' AND c.requested_at >= f.created_at"','"']),
 m('handed-over-batch-keeps-its-place',FIXES,[WD,'if(look==StaleManualFixes.LastLook.HANDED_OVER)refuse(c,attempt,StaleManualFixes.PUSHED);\n','\n']),
 m('handed-over-batch-row-still-fixes',FIXES,[ST,'            WorkReviewFixRows.handed(c, fixId, PUSHED, null);\n','']),
],
holds:[
 m('withdraws-when-no-build-begins',FIXES,[FX,'if (limit == null && transitions.begins(requested, history.size() + 1, clock.now(), WorkItemLifecycle.EntryMode.REVIEW_FIX))','if (limit == null)']),
 m('hold-is-asked-without-the-row-lock',FIXES,[RW,`review_id = ? ORDER BY run_id FOR UPDATE"`,`review_id = ? ORDER BY run_id"`]),
 m('stale-fix-holds-the-batch',FIXES,[RW,'MANUAL_FIX_LIVE + " AND NOT (" + StaleManualFixes.STALE + ")"','MANUAL_FIX_LIVE']),
 m('stale-fix-spoils-the-held-proof',FIXES,[RE,`\n                       AND NOT (other.kind='FIX' AND (""" + StaleManualFixes.STALE + """\n                       )))`,')']),
 m('stale-fix-refuses-the-recheck',FIXES,[RE,'WorkReviewFixRows.manualFixHolds(c, review)','WorkReviewFixRows.manualFixLive(c, review)']),
 m('recheck-does-not-ask-for-a-fix',FIXES,[RE,'WorkReviewFixRows.manualFixHolds(c, review)','false']),
],
cancels:[
 m('refused-ends-the-sweep',CANCELS,[RC,'if (tried(runId) == Sent.NOT_TAKEN) {','if (tried(runId) != Sent.TAKEN) {']),
 m('not-taken-does-not-end-the-sweep',CANCELS,[RC,'if (tried(runId) == Sent.NOT_TAKEN) {','if (tried(runId) == null) {']),
 m('unanswered-send-counts-as-refused',CANCELS,[RC,'unsent instanceof BrokerAckFailure answer && !answer.mayHaveLanded()','unsent instanceof BrokerAckFailure']),
 m('long-reason-is-stored',CANCELS,[RR,'if (reason.length() > RunCancels.MAX_REASON_CHARS) {','if (false) {']),
 m('longest-reason-is-refused',CANCELS,[RR,'if (reason.length() > RunCancels.MAX_REASON_CHARS) {','if (reason.length() >= RunCancels.MAX_REASON_CHARS) {']),
 m('cancel-is-stored-before-the-run-lock',CANCELS,[RC,'WHERE run_id = ? FOR KEY SHARE)"','WHERE run_id = ?)"']),
],
rows:[
 m('unknown-publication-is-not-in-hand',ROWS,[HB,'return isPublishedBy(c, runId, ownerId)\n                || exists','return exists']),
 m('publication-of-another-worker-is-in-hand',ROWS,[HB,'l.owner_id<>?)','l.owner_id<>? AND FALSE)']),
 m('failed-claim-is-not-kept',ROWS,[WR,'            answers.keep(request.runId()); // Here too: after a failure nobody knows what its publisher did.\n','']),
 m('own-lease-is-not-preserved',ROWS,[WR,'if(!registry.isStopping())leases.preserve(id);\n','\n']),
 m('stopping-worker-preserves-the-lease',ROWS,[WR,'if(!registry.isStopping())leases.preserve(id);','leases.preserve(id);']),
 m('check-is-not-kept',ROWS,[VW,'                answers.keep(command);\n','']),
 m('sent-check-is-never-released',ROWS,[UC,'if (!isOpen(attempt)) {','if (false) {']),
 m('unsent-check-is-released',ROWS,[UC,'if (!isOpen(attempt)) {','if (true) {']),
 m('check-with-no-result-is-not-open',ROWS,[VS,"OR state='running' AND owner_id=?)","OR FALSE AND state='running' AND owner_id=?)"]),
 m('unread-check-counts-as-sent',ROWS,[UC,'            return true;\n','            return false;\n']),
],
owed:[
 m('owed-result-is-not-in-hand',OWED,[OR,'        hand.owe(result.runId());\n','']),
 m('owed-send-goes-on-after-a-refusal',OWED,[OR,'return; // Each more','continue; // Each more']),
 m('owed-result-is-sent-twice',OWED,[OR,'                kept.remove(owed.result().runId());\n','']),
 m('owed-run-does-not-finish-its-work',OWED,[OR,'            owed.whenTaken().run();\n','']),
 m('stopping-worker-keeps-a-result',OWED,[RX,'if (!lane.registry().isStopping()) {','if (true) {']),
 m('repeated-cancel-writes-again',OWED,[CL,'if (!run.cancelled()) {','if (true) {']),
 m('noted-cancel-is-written-again',OWED,[LK,'if (!isNoted) {','if (true) {']),
 m('cancel-answers-with-the-run-after-it',OWED,[RG,'before.set(run);','before.set(run.asCancelled());']),
]};

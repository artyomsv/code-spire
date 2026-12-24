const W='spire-run-worker/src/main/java/dev/codespire/runworker/',O='spire-orchestrator/src/main/java/dev/codespire/orchestrator/';
const OW=W+'OwedResults.java',UA=W+'UnsentAnswers.java',RC=O+'factory/RunCancels.java',WK=O+'factory/RunCancelWaker.java';
const WT=':spire-run-worker:test --tests *.OwedResultsTest --tests *.UnsentOrderTest --tests *.DrainDuring*Test',OT=':spire-orchestrator:test --tests *.RunCancel*Test --tests *.WorkReviewFixWithdrawalIT';
const m=(id,tests,...edits)=>({id,tests,edits});
const STOP='            if (refused != null && !refused.equals(result.runId())) {\n                return;\n            }\n';
export const G={
worker:[
 m('owed-after-the-lock',WT,[OW,'            hand.owe(result.runId());\n            kept.put(result.runId(), new Owed(result, whenTaken));\n        }\n','            kept.put(result.runId(), new Owed(result, whenTaken));\n        }\n        hand.owe(result.runId());\n']),
 m('refused-result-stays-first',WT,[OW,'                goesLast(owed);\n','']),
 m('older-result-pays-for-the-newer',WT,[OW,'                if (kept.remove(owed.result().runId(), owed)) {\n                    hand.paid','                if (kept.remove(owed.result().runId()) != null) {\n                    hand.paid']),
 m('pass-does-not-stop',WT,[UA,STOP,'']),
 m('pass-stops-for-the-same-run-too',WT,[UA,'if (refused != null && !refused.equals(result.runId())) {','if (refused != null) {']),
 m('runs-in-the-old-order',WT,[W+'WorkRunStore.java','WHERE %s ORDER BY random() LIMIT 20','WHERE %s ORDER BY updated_at LIMIT 20']),
 m('checks-in-the-old-order',WT,[W+'WorkVerifyStore.java','sent_at IS NULL ORDER BY random() LIMIT 20','sent_at IS NULL ORDER BY created_at LIMIT 20']),
 m('permits-in-the-old-order',WT,[W+'DeclinedPermits.java','WHERE reported_at IS NULL ORDER BY random() LIMIT ?','WHERE reported_at IS NULL ORDER BY issued_at LIMIT ?']),
],
orchestrator:[
 m('refused-cancel-keeps-its-place',OT,[RC,"interval '30 seconds' WHERE run_id = ? AND next_try_at = ?\"),","interval '30 seconds' WHERE run_id = ? AND next_try_at = ? AND FALSE\"),"]),
 m('unanswered-cancel-keeps-its-place',OT,[RC,'next_try_at = now() WHERE run_id = ? AND next_try_at = ?");','next_try_at = now() WHERE run_id = ? AND next_try_at = ? AND FALSE");']),
 m('sent-cancel-forgets-a-start',OT,[RC,'                + " WHERE run_id = ? AND next_try_at = ?"),','                + " WHERE run_id = ? AND CAST(? AS timestamptz) IS NOT NULL"),']),
 m('started-run-goes-last',OT,[RC,"next_try_at = now() - interval '1 day' WHERE run_id = ?","next_try_at = now() WHERE run_id = ?"]),
 m('caller-sweeps-itself',OT,[RC,'        waker.soon(this::sweep);\n','        sweep();\n']),
 m('two-sweeps-at-a-time',OT,[WK,'        synchronized (oneAtATime) {\n','        {\n']),
 m('waker-stays-asked',OT,[WK,'            isAsked.set(false); // Before the rows are read: what is due after that asks again.\n','']),
 m('held-batch-wakes-nobody',OT,[O+'work/StaleManualFixes.java','                cancels.sendSoon();\n                return true;\n','                return true;\n']),
],
};

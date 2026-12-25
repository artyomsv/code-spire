const W='spire-run-worker/src/main/java/dev/codespire/runworker/';
const tests=':spire-run-worker:test --rerun '+['Permit*Test','TwoWorkers*Test','DeclinedPermit*Test','StoppingWorkerTest','HeldPublication*Test','WorkRunWorkerTest','WorkRunStoreTest','WorkerDrain*Test','Drain*Test'].map(x=>'--tests *.'+x).join(' ');
const b=(id,...edits)=>({id,tests,edits});
const R=W+'WorkRunWorker.java',C=W+'WorkPublicationClaims.java';
export const G={breaks:[
 b('w1-publish-does-not-ask-for-the-stop',[R,'            if(registry.isStopping())return false; // Before any question: a decline by one of them would not wait for a sibling.\n','']),
 b('w2-no-give-back-after-the-claim',[R,'            if(handBacks.gaveBack(request))return false; // The claim may have waited minutes, and a link to the build can take the time of the stop.\n','']),
 b('w3-every-refusal-warns',[C,'if (isInUse(request)) {','if (false) {']),
 b('w4-any-issue-of-the-permit',[C,"AND permit_id=? AND permit_issued_at=? AND state<>'ready'","AND permit_id=? AND state<>'ready'"],[C,`            ps.setTimestamp(3, Timestamp.from(request.permit().issuedAt()));
            try (ResultSet row = ps.executeQuery()) {
                return row.next();`,`            try (ResultSet row = ps.executeQuery()) {
                return row.next();`]),
]};

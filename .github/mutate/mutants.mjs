const WR='spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunWorker.java',T=':spire-run-worker:test --tests *.DrainDuringRecoveryTest --tests *.WorkRunWorkerTest --tests *.OwedResultsTest';
export const G={lease:[{id:'stopping-worker-preserves-the-lease',tests:T,edits:[[WR,'if(!registry.isStopping())leases.preserve(id);','leases.preserve(id);']]}]};

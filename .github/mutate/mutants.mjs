const R='spire-run-worker/src/main/',T=':spire-run-worker:test --tests *.PostedReportsTest --tests *.ProducerCloseShippedTest';
export const G={java:[
 {id:'results-have-no-acks-all',tests:T,edits:[[R+'resources/application.yml','behind the failure that needs them.\n        acks: all\n','behind the failure that needs them.\n']]},
 {id:'held-build-waits-with-the-start',tests:T,edits:[[R+'java/dev/codespire/runworker/HeldBuildObserver.java','worker.results.post(new RunResult.RunStarted(','worker.results.report(new RunResult.RunStarted(']]},
]};

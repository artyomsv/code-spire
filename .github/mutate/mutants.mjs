const D='deploy/README.md',CW='bash ./deploy/compose-worker.sh';
const OT=':spire-orchestrator:test --rerun --tests *.WorkHostWaitIT --tests *.WorkHostWaitSingleBuildIT';
const SAYS='the check of the guide gets its answer from the container';
const LINE="sudo docker run --rm alpine sh -c 'for port in 34767 34792 34732; do if nc -zw3 10.77.0.1 $port; then echo \"$port OPEN\"; else echo \"$port closed\"; fi; done'";
export const G={one:[
 {id:'11-held-build-is-a-start',tests:OT,expect:['WorkHostWaitIT.aRetryStartsFromTheBase','WorkHostWaitSingleBuildIT.'],edits:[['spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkVerifyHistory.java','&& !WorkRunHoldOutbox.isHeld(c, previous.runId());','&& (WorkRunHoldOutbox.isHeld(c, previous.runId()) || true);']]},
],
two:[
 {id:'24a-shell-says-closed',tests:CW,expect:[SAYS],count:1,edits:[[D,LINE,'for port in 34767 34792 34732; do sudo docker run --rm alpine nc -zw3 10.77.0.1 $port && echo "$port OPEN" || echo "$port closed"; done']]},
 {id:'24b-no-port-that-must-be-open',tests:CW,expect:[SAYS],count:1,edits:[[D,LINE,LINE.replace('34767 34792','34792')]]},
]};

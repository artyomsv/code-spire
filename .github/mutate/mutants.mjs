const Y='spire-run-worker/src/main/resources/application.yml',V='spire-orchestrator/src/main/resources/db/migration/V182__work_delivery_wait_notice.sql';
const WT=':spire-run-worker:test --tests *.StopTimeTest',OT=':spire-orchestrator:test --tests *.WorkDeliveryWaitShownIT';
const BOTH="reason IN ('build_store_unavailable', 'publisher_not_ready')",ONE="reason IN ('build_store_unavailable')";
export const G={
worker:[
 {id:'close-timeout-is-gone',tests:WT,edits:[[Y,'        close-timeout: 2000\n','']]},
 {id:'close-timeout-is-ten-seconds',tests:WT,edits:[[Y,'        close-timeout: 2000\n','        close-timeout: 10000\n']]},
],
store:[
 {id:'not-ready-is-not-told',tests:OT,edits:[[V,'OLD.'+BOTH,'OLD.'+ONE],[V,'NEW.'+BOTH,'NEW.'+ONE]]},
]};

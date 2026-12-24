const L='spire-run-worker/src/main/java/dev/codespire/runworker/LaneResults.java',T=':spire-run-worker:test --tests *.LaneResultsTest --tests *.RunLeftAtStopTest --tests *.RunDispatcherTest --tests *.OwedResultsTest';
const m=(id,o,n)=>({id,tests:T,edits:[[L,o,n]]});
export const G={lane:[
 m('too-large-batch-is-kept','RecordTooLargeException.class, RecordBatchTooLargeException.class, ','RecordTooLargeException.class, '),
 m('every-failure-gets-the-short-form','if (answer == Answer.REFUSED_AS_IT_IS && result instanceof','if (answer != Answer.TAKEN && result instanceof'),
 m('short-form-follows-a-taken-result','if (answer == Answer.REFUSED_AS_IT_IS && result instanceof','if (result instanceof'),
 m('only-the-first-cause-is-read','Stream.iterate(failure, Objects::nonNull, Throwable::getCause)','Stream.of(failure).map(Throwable::getCause).filter(Objects::nonNull)'),
 m('every-refusal-is-the-record','return isTheRecord ? Answer.REFUSED_AS_IT_IS : Answer.NOT_TAKEN;','return Answer.REFUSED_AS_IT_IS;'),
 m('thrown-refusal-is-not-read','            LOG.errorf(e, "the channel refused %s", describe(result));\n            return refusalOf(e);','            LOG.errorf(e, "the channel refused %s", describe(result));\n            return Answer.NOT_TAKEN;'),
 m('interrupt-counts-as-a-refusal','            LOG.errorf(e, "interrupted publishing %s", describe(result));\n            return Answer.NOT_TAKEN;','            LOG.errorf(e, "interrupted publishing %s", describe(result));\n            return Answer.REFUSED_AS_IT_IS;'),
 m('silence-counts-as-a-refusal','ackSeconds, describe(result));\n            return Answer.NOT_TAKEN;','ackSeconds, describe(result));\n            return Answer.REFUSED_AS_IT_IS;'),
]};

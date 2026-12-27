import type { ReactNode } from 'react';
import { Link } from 'react-router';
import type { RunFailure, RunView } from '../api';
import { CopyableValue } from '../render';
import { RunFields } from './RunCard';
import { credentialSettingsPath, failureConsequence } from './runFailureWords';
import { runRefusal } from './runRefusals';
import VendorMessage from './VendorMessage';

/** The joined line as the worker wrote it: all that a run from before the parts has, and the log's own words for the rest. */
function JoinedDetail({ detail, open }: { detail: string | null; open: boolean }) {
  if (!detail) return open ? <p className="prov-sub">No detail was recorded.</p> : null;
  return <details className="error-detail" open={open}>
    <summary>Full detail</summary>
    <pre className="mono">{detail}</pre>
  </details>;
}

function identifiers(failure: RunFailure): [string, ReactNode][] {
  const rows: [string, ReactNode][] = [];
  if (failure.sessionId) rows.push(['Session', <CopyableValue text={failure.sessionId} mono copyTitle="Copy the session id" />]);
  if (failure.requestId) rows.push(['Last request', <CopyableValue text={failure.requestId} mono copyTitle="Copy the request id" />]);
  return rows;
}

/** Why a run failed: the run page and the review page show the same body. */
export default function RunFailureBody({ run }: { run: RunView }) {
  const failure = run.failure;
  const refusal = runRefusal(run.failureCause, run.failureDetail);
  // An older server sends no failure in words.
  if (!failure) return <>
    <p>{run.failureCause ?? 'Unknown cause'}</p>{refusal && <p>{refusal}</p>}
    <p className="run-task">{run.failureDetail ?? 'not recorded'}</p>
  </>;
  const isReported = !!(failure.message || failure.reportedCode);
  const ids = identifiers(failure);
  const settings = credentialSettingsPath(run, failure);
  return <>
    <p className="run-failure-title"><strong>{failure.title}</strong> <code>{failure.code}</code></p>
    {refusal && <p>{refusal}</p>}
    {isReported && <div className="run-failure-report">
      <p className="prov-sub">{run.harness} reported{failure.reportedCode && <> <code>{failure.reportedCode}</code></>}</p>
      {failure.message && <VendorMessage text={failure.message} />}
    </div>}
    {ids.length > 0 && <RunFields rows={ids} />}
    <p className="run-failure-consequence">{failureConsequence(run, failure)}</p>
    {settings && <p><Link to={settings}>Check the credential in Settings → AI providers</Link></p>}
    <JoinedDetail detail={run.failureDetail} open={!isReported} />
  </>;
}

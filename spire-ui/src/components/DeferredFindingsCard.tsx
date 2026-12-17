import type { DeferredFinding } from '../api';
import { shortSha } from '../render';

/** The new findings the rounds did not post, because they do not block (severity ladder). Hidden when there are none. */
export default function DeferredFindingsCard({ findings }: { findings?: DeferredFinding[] }) {
  if (!findings?.length) return null;
  return (
    <div className="card">
      <div className="head">
        <span className="k">//</span>
        <h3>Not posted ({findings.length})</h3>
      </div>
      <div className="body">
        <p className="prov-sub">These findings do not block. A later commit may have fixed them.</p>
        {findings.map((finding, index) => (
          <div key={`${finding.round}-${index}`} className={`finding ${finding.severity}`}>
            <div className="stripe"></div>
            <div className="fbody">
              <div className="frow">
                <span className="sev">{finding.severity}</span>
                <span className="loc">{`${finding.path}:${finding.line}`}</span>
                <span className="recon-verdict">{shortSha(finding.commit)}</span>
              </div>
              <div className="msg">{finding.message}</div>
            </div>
          </div>
        ))}
      </div>
    </div>
  );
}

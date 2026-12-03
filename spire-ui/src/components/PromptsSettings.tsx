import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useNavigate, useSearchParams } from 'react-router';
import { AlertTriangle, ChevronRight, FileText } from 'lucide-react';
import { fetchPrompts, GLOBAL_SCOPE, promptsKey, type PromptView } from '../api';

const NO_PROMPTS: PromptView[] = [];
import PromptScopePicker from './PromptScopePicker';
import { KIND_LABELS, provenanceTag } from './promptKinds';

// One-line purpose per kind, shown under the label on the list page.
const KIND_BLURBS: Record<string, string> = {
  review: 'The main code-review prompt — what to look for and how findings are reported.',
  reconcile: 'Re-review verdicts — judging prior findings against the follow-up changes.',
  followup: 'In-thread replies when an author responds to a review comment.',
  'lens-security': 'Checks added under the built-in security lens of every review.',
  'lens-correctness': 'Checks added under the built-in correctness and design lens.',
  'lens-rules': 'Checks added under the built-in rules lens.',
  'lens-tests': 'Checks added under the built-in tests and docs lens.',
};

/** `?scope=` in the URL, or GLOBAL_SCOPE when absent -- so a reload or a shared link lands on
 *  the same repository the operator was looking at. */
function scopeFrom(params: URLSearchParams): string {
  return params.get('scope') ?? GLOBAL_SCOPE;
}

export default function PromptsSettings() {
  const navigate = useNavigate();
  const [searchParams, setSearchParams] = useSearchParams();
  const scope = scopeFrom(searchParams);
  // A scope change keeps the last list on screen until the new scope's list answers, as before.
  const read = useQuery({ queryKey: promptsKey(scope), queryFn: () => fetchPrompts(scope), placeholderData: keepPreviousData });
  const prompts = read.data ?? NO_PROMPTS;
  const loading = read.data === undefined && !read.error;
  const error = read.error ? (read.error instanceof Error ? read.error.message : String(read.error)) : null;

  function onScopeChange(next: string) {
    setSearchParams(next === GLOBAL_SCOPE ? {} : { scope: next });
  }

  function openKind(kind: string) {
    navigate(scope === GLOBAL_SCOPE ? `/settings/prompts/${kind}` : `/settings/prompts/${kind}?scope=${encodeURIComponent(scope)}`);
  }

  return (
    <section className="content">
      {error && (
        <div className="card" style={{ padding: '14px 18px', color: 'var(--crit)', fontSize: 13, marginBottom: 18 }}>
          {error}
        </div>
      )}
      <div className="card">
        <div className="prov-head">
          <h3 className="prov-title">Prompts</h3>
          <PromptScopePicker value={scope} onChange={onScopeChange} />
        </div>
        <p className="prov-note">
          The prompts Code Spire sends to the LLM. Edit the instructions and place variables — the
          security fence and output format are always enforced. Select a prompt to edit.
        </p>
        {loading ? (
          <div style={{ padding: '18px', color: 'var(--text-3)', fontSize: 13 }}>Loading…</div>
        ) : (
          <div className="prompt-list">
            {prompts.map((p) => {
              const tag = provenanceTag(scope, p.inheritedFrom);
              return (
                <button key={p.kind} type="button" className="prompt-row" onClick={() => openKind(p.kind)}>
                  <FileText size={16} aria-hidden="true" className="prompt-row-icon" />
                  <div className="prompt-row-main">
                    <div className="prompt-row-title">
                      {KIND_LABELS[p.kind] ?? p.kind}
                      <span className={`prompt-tag ${tag.className}`}>{tag.text}</span>
                      {/* Same ownership gate as PromptDetail's banner (`ownScope`): a repo scope with
                          no override of its own reports the INHERITED global row's drift, and there is
                          nothing at this scope to act on -- the row's own "Update available" link led
                          nowhere. */}
                      {p.defaultDrifted && (p.inheritedFrom === 'repo' || scope === GLOBAL_SCOPE) && (
                        <span
                          className="prompt-tag is-drifted"
                          title="The built-in default has changed since this was customized"
                        >
                          <AlertTriangle size={11} aria-hidden="true" /> Update available
                        </span>
                      )}
                    </div>
                    <div className="prompt-row-sub">{KIND_BLURBS[p.kind] ?? ''}</div>
                  </div>
                  <ChevronRight size={16} aria-hidden="true" className="prompt-row-chev" />
                </button>
              );
            })}
          </div>
        )}
      </div>
    </section>
  );
}

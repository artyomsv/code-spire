import { useEffect, useRef, useState } from 'react';
import { hashKey, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate, useParams, useSearchParams } from 'react-router';
import { AlertTriangle, ArrowLeft, FileText } from 'lucide-react';
import { acceptPromptDefault, fetchPrompt, GLOBAL_SCOPE, promptKey, promptsKey, resetPrompt, savePrompt, type PromptView } from '../api';
import { updateLive, writeLive } from '../liveCache';
import AutoTextarea from './AutoTextarea';
import PromptDriftBanner, { type PromptDrift } from './PromptDriftBanner';
import ProvenanceLine from './PromptProvenance';
import PromptSamplePicker from './PromptSamplePicker';
import ResetPromptButton from './ResetPromptButton';
import { isLensAddition, KIND_LABELS } from './promptKinds';

function driftOf(v: PromptView): PromptDrift {
  return {
    baseKnown: v.baseKnown,
    defaultDrifted: v.defaultDrifted,
    currentDefaultSystem: v.currentDefaultSystem,
    currentDefaultBody: v.currentDefaultBody,
    baseSystem: v.baseSystem,
    baseBody: v.baseBody,
  };
}

// Matches the server's PromptValidation token pattern — used only for the client-side
// "missing required variable" hint; the server is still the source of truth on Save.
const VARIABLE_TOKEN = /\{\{\s*([a-zA-Z_][a-zA-Z0-9_]*)\s*}}/g;

function referencedVariables(text: string): Set<string> {
  const names = new Set<string>();
  for (const m of text.matchAll(VARIABLE_TOKEN)) names.add(m[1]);
  return names;
}

/** The per-kind edit page (`/settings/prompts/:kind`): loads the effective template by kind and
 *  renders the editor. A missing/unknown kind surfaces the server's 404 as an inline error.
 *  Scope lives in `?scope=` -- read here, threaded through every mutation, and carried back onto
 *  the "All prompts" link so leaving and returning keeps the same repository selected. */
export default function PromptDetail() {
  const { kind = '' } = useParams();
  const [searchParams] = useSearchParams();
  const scope = searchParams.get('scope') ?? GLOBAL_SCOPE;
  // Each kind and scope is its own visit: moving away and back starts over, so the editor never opens from a copy
  // read before (review of PR 361, M-1).
  return <PromptPage key={`${kind}:${scope}`} kind={kind} scope={scope} />;
}

function PromptPage({ kind, scope }: { kind: string; scope: string }) {
  const navigate = useNavigate();
  const read = useQuery({ queryKey: promptKey(kind, scope), queryFn: () => fetchPrompt(kind, scope) });
  const error = read.error ? (read.error instanceof Error ? read.error.message : String(read.error)) : null;
  // The editor keeps its own copy of the text, so it opens only from a read made on this visit (a cached copy may be
  // out of date), and stays open after a failed re-read rather than lose what the operator typed.
  const [opened, setOpened] = useState(false);
  const fresh = read.isFetchedAfterMount && read.isSuccess;
  useEffect(() => {
    if (fresh) setOpened(true);
  }, [fresh]);
  const view = opened ? read.data ?? null : null;
  const loading = !view;

  const backHref = scope === GLOBAL_SCOPE ? '/settings/prompts' : `/settings/prompts?scope=${encodeURIComponent(scope)}`;

  return (
    <section className="content">
      <button type="button" className="btn-ghost prompt-back" onClick={() => navigate(backHref)}>
        <ArrowLeft size={14} aria-hidden="true" /> All prompts
      </button>
      {error && (
        <div className="card" style={{ padding: '14px 18px', color: 'var(--crit)', fontSize: 13 }}>
          {error}
        </div>
      )}
      {!error && (loading || !view) && (
        <div className="card">
          <div style={{ padding: '20px 18px', color: 'var(--text-3)', fontSize: 13 }}>Loading…</div>
        </div>
      )}
      {view && <PromptEditor key={`${view.kind}:${view.scope}`} initial={view} />}
    </section>
  );
}

type Busy = 'save' | 'reset' | 'accept' | null;

function PromptEditor({ initial }: { initial: PromptView }) {
  const client = useQueryClient();
  /**
   * What the server now holds for this kind and scope: this page's entry and the list's row at once (the list is
   * not read again before an operator can go back to it), and every other scope re-read, since a scope below this
   * one may inherit what changed.
   */
  function publish(view: PromptView) {
    const own = promptKey(initial.kind, initial.scope);
    const list = promptsKey(initial.scope);
    writeLive(client, own, view);
    updateLive<PromptView[] | undefined>(client, list, (rows) => rows?.map((row) => (row.kind === view.kind ? view : row)));
    // Cancel first: a first read still out may have started before the save, and an invalidate would only join it
    // (review of PR 361, M-2). The cancelled reads that are on screen are read again.
    const others = { queryKey: ['prompt'], predicate: (q: { queryKey: readonly unknown[] }) => hashKey(q.queryKey) !== hashKey(own) };
    void client.cancelQueries(others).then(() => client.invalidateQueries(others));
    void client.cancelQueries({ queryKey: ['prompts'] }).then(() => client.invalidateQueries({ queryKey: ['prompts'] }));
  }
  const [system, setSystem] = useState(initial.system);
  const [body, setBody] = useState(initial.body);
  // A lens addition is one text under a locked lens: no body, no variables (review quality increment 2b).
  const lens = isLensAddition(initial.kind);
  const [customized, setCustomized] = useState(initial.customized);
  // Tracked alongside `customized` rather than re-derived from `initial`, which is stale as soon
  // as save/reset/accept-default changes which row now supplies the effective text.
  const [inheritedFrom, setInheritedFrom] = useState<PromptView['inheritedFrom']>(initial.inheritedFrom);
  const [drift, setDrift] = useState<PromptDrift>(driftOf(initial));
  const [busy, setBusy] = useState<Busy>(null);
  const [error, setError] = useState<string | null>(null);
  // Remounts PromptSamplePicker on save/reset, the same way the old inline preview was cleared —
  // stale sample text and a stale review selection must not survive a system/body change the
  // operator did not ask this preview to reflect.
  const [previewGen, setPreviewGen] = useState(0);
  const bodyRef = useRef<HTMLTextAreaElement>(null);

  const missingRequired = initial.palette.filter((v) => v.required && !referencedVariables(body).has(v.name));

  // `PromptRegistry.drift`/`acceptCurrentDefault`/`reset` are scope-exact (drift is a property of
  // ONE customization), but `effective` resolves repo -> global -> default and reports the RESOLVED
  // row's drift/customized flags. So a repo scope with no override of its own, inheriting a drifted
  // global row, would otherwise show a banner whose two actions match zero rows (repo has no row to
  // delete, no row to re-stamp) and a "Custom" badge sitting above "Inherited from global". Both are
  // gated on the scope that actually owns the row this view is reporting on: this scope's own repo
  // override, or the global scope reporting on its own row.
  const ownScope = inheritedFrom === 'repo' || initial.scope === GLOBAL_SCOPE;

  function insertVariable(name: string) {
    const token = `{{${name}}}`;
    const el = bodyRef.current;
    if (!el) {
      setBody((b) => b + token);
      return;
    }
    const start = el.selectionStart ?? body.length;
    const end = el.selectionEnd ?? body.length;
    setBody(body.slice(0, start) + token + body.slice(end));
    requestAnimationFrame(() => {
      el.focus();
      el.setSelectionRange(start + token.length, start + token.length);
    });
  }

  async function onSave() {
    setBusy('save');
    setError(null);
    try {
      const saved = await savePrompt(initial.kind, system, body, initial.scope);
      publish(saved);
      setCustomized(saved.customized);
      setInheritedFrom(saved.inheritedFrom);
      setDrift(driftOf(saved));
      setPreviewGen((g) => g + 1);
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      setBusy(null);
    }
  }

  async function onReset() {
    setBusy('reset');
    setError(null);
    try {
      await resetPrompt(initial.kind, initial.scope);
      // Re-fetch the now-effective (default-or-inherited) template rather than reusing `initial`,
      // which still holds the custom text when this scope was customized on load.
      const fresh = await fetchPrompt(initial.kind, initial.scope);
      publish(fresh);
      setSystem(fresh.system);
      setBody(fresh.body);
      setCustomized(fresh.customized);
      setInheritedFrom(fresh.inheritedFrom);
      setDrift(driftOf(fresh));
      setPreviewGen((g) => g + 1);
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      setBusy(null);
    }
  }

  /** Keep mine: re-stamp the ancestor, leaving `system`/`body` byte-identical. */
  async function onAcceptDefault() {
    setBusy('accept');
    setError(null);
    try {
      await acceptPromptDefault(initial.kind, initial.scope);
      const fresh = await fetchPrompt(initial.kind, initial.scope);
      publish(fresh);
      setInheritedFrom(fresh.inheritedFrom);
      setDrift(driftOf(fresh));
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      setBusy(null);
    }
  }

  return (
    <div className="card">
      <div className="head">
        <FileText size={15} aria-hidden="true" />
        <h3>{KIND_LABELS[initial.kind] ?? initial.kind}</h3>
        {customized && ownScope && (
          <span
            className="badge"
            title={initial.updatedAt ? `Last saved ${new Date(initial.updatedAt).toLocaleString()}` : undefined}
          >
            Custom
          </span>
        )}
      </div>
      <ProvenanceLine scope={initial.scope} inheritedFrom={inheritedFrom} />
      <div className="body" style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
        {ownScope && (
          <PromptDriftBanner
            drift={drift}
            busy={busy !== null}
            onTakeDefault={() => void onReset()}
            onKeepMine={() => void onAcceptDefault()}
          />
        )}

        {lens && (
          <div className="ctx-preview-item">
            <div className="ctx-preview-title">The built-in lens (locked, always included)</div>
            <pre className="ctx-preview-body">{initial.lockedSuffixPreview}</pre>
          </div>
        )}

        <label className="field">
          <span>{lens ? 'Lines added to this lens' : 'Instructions (system)'}</span>
          <AutoTextarea value={system} onChange={(e) => setSystem(e.target.value)} rows={4} disabled={busy !== null} />
          <small className="field-hint">
            {lens
              ? 'One check per line, for example "- Every new endpoint logs who called it." Added under the lens above; at most 2000 characters.'
              : 'Persona and instructions — variables may only appear in the body.'}
          </small>
        </label>

        {!lens && (
          <>
            <label className="field">
              <span>Body</span>
              <AutoTextarea
                ref={bodyRef}
                className="mono"
                value={body}
                onChange={(e) => setBody(e.target.value)}
                rows={10}
                disabled={busy !== null}
              />
            </label>

            <div className="chips">
              {initial.palette.map((v) => (
                <button
                  key={v.name}
                  type="button"
                  className="chip"
                  onClick={() => insertVariable(v.name)}
                  disabled={busy !== null}
                  title={v.description}
                >
                  {`{{${v.name}}}`}
                  {v.required && <span className="n">required</span>}
                  {v.fenced && <span className="n">fenced</span>}
                </button>
              ))}
            </div>

            <div className="ctx-preview-item">
              <div className="ctx-preview-title">Always appended to the system instructions (locked)</div>
              <pre className="ctx-preview-body">{initial.lockedSuffixPreview}</pre>
            </div>
          </>
        )}

        {missingRequired.length > 0 && (
          <div className="modal-msg modal-error">
            <AlertTriangle size={14} aria-hidden="true" /> Missing required variable
            {missingRequired.length > 1 ? 's' : ''}: {missingRequired.map((v) => `{{${v.name}}}`).join(', ')}
          </div>
        )}

        {error && (
          <div className="modal-msg modal-error">
            <AlertTriangle size={14} aria-hidden="true" /> {error}
          </div>
        )}

        <div className="prov-actions" style={{ marginTop: 4 }}>
          <ResetPromptButton promptName={KIND_LABELS[initial.kind] ?? initial.kind} disabled={busy !== null} onReset={onReset} />
          <button
            type="button"
            className="btn"
            disabled={busy !== null || missingRequired.length > 0}
            onClick={() => void onSave()}
          >
            {busy === 'save' ? 'Saving…' : 'Save'}
          </button>
        </div>

        {/* A lens addition has no variables, so a sample review would show nothing the locked lens above does not. */}
        {!lens && (
          <PromptSamplePicker
            key={previewGen}
            kind={initial.kind}
            system={system}
            body={body}
            disabled={busy !== null}
            scope={initial.scope}
          />
        )}
      </div>
    </div>
  );
}

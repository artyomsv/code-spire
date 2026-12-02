import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { AlertTriangle, Eye } from 'lucide-react';
import { fetchReviewPage, GLOBAL_SCOPE, previewPrompt, reviewKeys, type PromptPreview, type ReviewSummary } from '../api';
import Select from './Select';
import SettingField from './SettingField';
import Tooltip from './Tooltip';

const NO_SAMPLE = '';
const NO_REVIEWS: ReviewSummary[] = [];
/** The newest live reviews to pick a sample from. One read: a change notice never re-reads the sample. */
const readSamples = async () =>
  (await fetchReviewPage({ offset: 0, limit: 50, filter: 'all', q: '', includeArchived: false, todayFrom: new Date().toISOString() })).items;

interface PromptSamplePickerProps {
  kind: string;
  system: string;
  body: string;
  disabled?: boolean;
  scope?: string;
}

/**
 * Runs a candidate prompt against a REAL review the deployment already has, or against no review
 * at all. "No sample" is the default and stays fully functional even when the review list can't be
 * loaded — the annotated preview needs no sample, and a deployment with zero reviews (or a flaky
 * reviews endpoint) must not lose the ability to preview at all.
 *
 * Owns the review list, the selection, the preview call and the result panel; `PromptDetail` only
 * supplies the candidate `system`/`body` text being edited (and the scope it is being edited at —
 * threaded through to `previewPrompt` so a caller who typos the endpoint gets the fail-loud 400 the
 * server's own javadoc argues for, rather than silently previewing at global scope).
 */
export default function PromptSamplePicker({ kind, system, body, disabled, scope = GLOBAL_SCOPE }: PromptSamplePickerProps) {
  // Its own entry, not a list page's: a failed read here shows nothing on the reviews page, and the picker can do
  // without a sample.
  const read = useQuery({ queryKey: reviewKeys.sample(), queryFn: readSamples, staleTime: Infinity });
  const reviews = read.data ?? NO_REVIEWS;
  const [reviewId, setReviewId] = useState(NO_SAMPLE);
  const [preview, setPreview] = useState<PromptPreview | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);


  async function onPreview() {
    setBusy(true);
    setError(null);
    try {
      setPreview(await previewPrompt(kind, system, body, reviewId || undefined, scope));
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      setBusy(false);
    }
  }

  const options = [
    { value: NO_SAMPLE, label: 'No sample — show variable slots' },
    ...reviews.map((r) => ({ value: r.id, label: `${r.workspace}/${r.slug}#${r.pr}` })),
  ];

  return (
    <div className="prompt-sample-picker">
      <div className="prov-actions" style={{ marginTop: 4 }}>
        <SettingField label="Sample" scope="prompt preview"
          hint="A recent review to fill the prompt's variables with, or none to show the variable slots.">
          <Select
            ariaLabel="Sample review"
            value={reviewId}
            options={options}
            onChange={setReviewId}
            disabled={disabled || busy}
          />
        </SettingField>
        <Tooltip label="Preview">
          <button
            type="button"
            className="btn-ghost"
            aria-label="Preview"
            disabled={disabled || busy}
            onClick={() => void onPreview()}
          >
            <Eye size={14} aria-hidden="true" />
          </button>
        </Tooltip>
      </div>

      {error && (
        <div className="modal-msg modal-error">
          <AlertTriangle size={14} aria-hidden="true" /> {error}
        </div>
      )}

      {preview && <PreviewPanel preview={preview} />}
    </div>
  );
}

function PreviewPanel({ preview }: { preview: PromptPreview }) {
  return (
    <div className="ctx-preview" style={{ marginTop: 14 }}>
      {preview.errors.length > 0 && (
        <div className="modal-msg modal-error">
          {preview.errors.map((e) => (
            <div key={e}>{e}</div>
          ))}
        </div>
      )}
      {preview.unavailableReason && <div className="field-hint">{preview.unavailableReason}</div>}
      <div className="ctx-preview-item">
        <div className="ctx-preview-title">System (with locked suffix)</div>
        <pre className="ctx-preview-body">{preview.system}</pre>
      </div>
      <div className="ctx-preview-item">
        <div className="ctx-preview-title">User (variable slots annotated)</div>
        <pre className="ctx-preview-body">{preview.user}</pre>
      </div>
    </div>
  );
}

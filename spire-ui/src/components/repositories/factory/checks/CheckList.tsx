import { useState } from 'react';
import { Link } from 'react-router';
import { Plus } from 'lucide-react';
import CheckRow from './CheckRow';
import { moveCheck, withLines, withNewCheck, type CheckEntry, type ToolOffer } from './toolRules';
import { useFocusNext } from './useFocusNext';

/** Whether the images of checks with tools can be made now, as the server says it. */
export type CheckImagesState = 'READY' | 'REGISTRY_REQUIRED' | 'NO_WORKER';

interface Props {
  checks: CheckEntry[];
  /** What this version offers; undefined while it is not read, and from an older server. */
  offers: ToolOffer[] | undefined;
  images: CheckImagesState | undefined;
  onChange: (checks: CheckEntry[]) => void;
}

/** What stops the images of these checks now. Save stays on: the server decides, and a registry can be added in another tab. */
function ImagesNotice({ images }: Pick<Props, 'images'>) {
  if (images === 'REGISTRY_REQUIRED') return <p className="prov-error" role="alert">
    A check with tools needs an image registry, and none is ready. Until then this setup cannot be saved with tools.{' '}
    <Link to="/settings/image-registries" target="_blank" rel="noreferrer">Open Image registries</Link> (in a new tab).</p>;
  if (images === 'NO_WORKER') return <p className="factory-note" role="status">
    No run worker that can make the images of these tools is at work now. You can save, but these checks cannot run until one is.</p>;
  return null;
}

/** The check commands of a build setup, in the order in which they run, each with the tools of its own image. */
export default function CheckList({ checks, offers, images, onChange }: Props) {
  const [picking, setPicking] = useState<number | null>(null);
  const { root, focusNext } = useFocusNext<HTMLElement>();
  const canPick = !!offers?.length;

  const add = () => {
    const added = withNewCheck(checks);
    onChange(added.checks);
    setPicking(added.key);
    focusNext(`command-${added.key}`);
  };
  const remove = (index: number) => {
    const neighbour = checks[index + 1] ?? checks[index - 1];
    onChange(checks.filter((_, at) => at !== index));
    focusNext(...(neighbour ? [`command-${neighbour.key}`] : []), 'new-check');
  };

  return <section ref={root} className="check-list" aria-label="Checks">
    <h4>Checks</h4>
    <p className="factory-note">They run in order on a clean copy of the build. The first failure stops the rest.{' '}
      {canPick ? 'A check with tools runs in an image with only its own tools.' : 'They run in the agent image, so it must hold the tools they need.'}{' '}
      A command that downloads needs “What it may open”.</p>
    {offers?.length === 0 && <p className="factory-note">This version has no tools to pick.</p>}
    {checks.length > 0 && <ol className="check-rows">{checks.map((check, index) => <CheckRow key={check.key} check={check} number={index + 1}
      isLast={index === checks.length - 1} offers={offers} isPicking={picking === check.key}
      onChange={changed => onChange(checks.map(other => other.key === changed.key ? changed : other))}
      onLines={pasted => onChange(withLines(checks, index, pasted))} onMove={by => onChange(moveCheck(checks, index, by))} onRemove={() => remove(index)}
      onPick={isOpen => setPicking(isOpen ? check.key : null)} focusNext={focusNext} />)}</ol>}
    {checks.some(check => check.tools.length > 0) && <ImagesNotice images={images} />}
    <div><button className="btn-ghost sm tool-add" type="button" data-focus="new-check" onClick={add}><Plus size={13} aria-hidden="true" />Add a check</button></div>
    {checks.length === 0 && <p className="factory-note" role="status">No checks: builds are not verified. With verify on auto they go on, and the pull request says so; on approve each one waits for a person; with verify off the item ends as not eligible.</p>}
  </section>;
}

import { Check, TriangleAlert } from 'lucide-react';
import { takenBy, type ToolOffer } from './toolRules';

interface Props {
  id: string;
  /** The number of the check, as the form shows it. */
  number: number;
  tools: string[];
  offers: ToolOffer[];
  onToggle: (id: string) => void;
  onDone: () => void;
}

/**
 * The tools that a check can have, by group and short name; the title of each has the full version. A second tool of one
 * kind cannot be picked, and its title names the first. A security fault is said here, before the pick.
 */
export default function ToolPicker({ id, number, tools, offers, onToggle, onDone }: Props) {
  const groups = [...new Set(offers.map(offer => offer.group))];
  return <div id={id} className="tool-pick" role="group" aria-label={`Tools for check ${number}`}
    onKeyDown={event => { if (event.key === 'Escape') { event.stopPropagation(); onDone(); } }}>
    {groups.map(group => <div key={group}>
      <h5>{group}</h5>
      <div className="chips">{offers.filter(offer => offer.group === group).map(offer => {
        const isOn = tools.includes(offer.id);
        const other = isOn ? undefined : takenBy(offer, tools, offers);
        // aria-disabled and not disabled: the keyboard still reaches it, so a screen reader says why it is off.
        return <button key={offer.id} className={isOn ? 'chip on' : 'chip'} type="button" aria-pressed={isOn} aria-disabled={other ? true : undefined}
          title={other ? `${offer.label}. This check has ${other.name} already` : offer.label} onClick={() => { if (!other) onToggle(offer.id); }}>
          {isOn && <Check size={13} aria-hidden="true" />}{offer.fault && <TriangleAlert size={13} aria-hidden="true" />}{offer.name}</button>;
      })}</div>
      {/* The row says it of a tool that is picked. */}
      {offers.filter(offer => offer.group === group && offer.fault && !tools.includes(offer.id)).map(({ id: tool, name, fault }) =>
        <p key={tool} className="factory-note tool-fault"><TriangleAlert size={13} aria-hidden="true" /> {name}: {fault}</p>)}
    </div>)}
    <div className="tool-pick-foot">
      <span className="factory-note">One version of each tool for a check. Remove the first to pick another.</span>
      <button className="btn-ghost sm" type="button" onClick={onDone}>Done</button>
    </div>
  </div>;
}

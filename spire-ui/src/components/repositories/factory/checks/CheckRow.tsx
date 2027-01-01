import { useId, type ClipboardEvent } from 'react';
import { ChevronDown, ChevronUp, Plus, TriangleAlert, X } from 'lucide-react';
import ToolPicker from './ToolPicker';
import { toolName, toolProblem, type CheckEntry, type PastedLines, type ToolOffer } from './toolRules';

interface Props {
  check: CheckEntry;
  number: number;
  isLast: boolean;
  offers: ToolOffer[] | undefined;
  isPicking: boolean;
  onChange: (check: CheckEntry) => void;
  /** A paste of several commands, one on each line. */
  onLines: (pasted: PastedLines) => void;
  onMove: (by: -1 | 1) => void;
  onRemove: () => void;
  onPick: (isOpen: boolean) => void;
  focusNext: (...names: string[]) => void;
}

/** One check: its command, its place in the order, and the tools that its image has. */
export default function CheckRow({ check, number, isLast, offers, isPicking, onChange, onLines, onMove, onRemove, onPick, focusNext }: Props) {
  const picker = useId();
  const { key, command, tools } = check;
  const canPick = !!offers?.length;
  const problem = toolProblem(tools, offers);
  const faults = offers?.filter(offer => offer.fault && tools.includes(offer.id)) ?? [];
  const removeTool = (index: number) => {
    onChange({ ...check, tools: tools.filter((_, at) => at !== index) });
    focusNext(`tool-${key}-${index}`, `tool-${key}-${index - 1}`, `add-${key}`, `command-${key}`);
  };
  // An input drops the line breaks of a paste, which would make one wrong command of many.
  const paste = (event: ClipboardEvent<HTMLInputElement>) => {
    const lines = event.clipboardData.getData('text').split(/[\r\n]+/).map(line => line.trim()).filter(Boolean);
    if (lines.length < 2) return;
    event.preventDefault();
    const { selectionStart, selectionEnd } = event.currentTarget;
    const start = selectionStart ?? command.length, end = selectionEnd ?? command.length;
    // What was selected is replaced, as in every paste.
    onLines({ lines, kept: command.slice(0, start) + command.slice(end), isBefore: start === 0 });
  };
  const toggle = (id: string) => onChange({ ...check, tools: tools.includes(id) ? tools.filter(tool => tool !== id) : [...tools, id] });
  const closePicker = () => { onPick(false); focusNext(`add-${key}`); };
  return <li className="check-row">
    <span className="plan-n" aria-hidden="true">{number}</span>
    <div className="check-main">
      <div className="check-top">
        <input className="mono" data-focus={`command-${key}`} aria-label={`Command ${number}`} placeholder="mvn -B test" value={command} onPaste={paste}
          onChange={event => onChange({ ...check, command: event.target.value })} />
        <button className="iconbtn" type="button" data-focus={`up-${key}`} aria-label={`Move check ${number} up`} disabled={number === 1}
          onClick={() => { onMove(-1); focusNext(`up-${key}`, `down-${key}`); }}><ChevronUp size={15} aria-hidden="true" /></button>
        <button className="iconbtn" type="button" data-focus={`down-${key}`} aria-label={`Move check ${number} down`} disabled={isLast}
          onClick={() => { onMove(1); focusNext(`down-${key}`, `up-${key}`); }}><ChevronDown size={15} aria-hidden="true" /></button>
        <button className="iconbtn" type="button" aria-label={`Remove check ${number}`} onClick={onRemove}><X size={15} aria-hidden="true" /></button>
      </div>
      {(canPick || tools.length > 0) && <div className="chips check-tools" role="group" aria-label={`Tools of check ${number}`}>
        <span className="check-label">Tools</span>
        {tools.map((id, index) => <span key={`${id}-${index}`} className="chip-x">{toolName(id, offers)}
          <button type="button" data-focus={`tool-${key}-${index}`} aria-label={`Remove ${toolName(id, offers)}`} onClick={() => removeTool(index)}>
            <X size={12} aria-hidden="true" /></button></span>)}
        {tools.length === 0 && <span className="factory-note">none: runs in the agent image, as today</span>}
        {canPick && <button className="btn-ghost sm tool-add" type="button" data-focus={`add-${key}`} aria-expanded={isPicking}
          aria-controls={isPicking ? picker : undefined} onClick={() => onPick(!isPicking)}><Plus size={13} aria-hidden="true" />Add a tool</button>}
      </div>}
      {faults.map(({ id, name, fault }) => <p key={id} className="factory-note tool-fault"><TriangleAlert size={13} aria-hidden="true" /> {name}: {fault}</p>)}
      {problem && <p className="prov-error" role="alert">{problem}</p>}
      {isPicking && offers && offers.length > 0 && <ToolPicker id={picker} number={number} tools={tools} offers={offers} onToggle={toggle} onDone={closePicker} />}
    </div>
  </li>;
}

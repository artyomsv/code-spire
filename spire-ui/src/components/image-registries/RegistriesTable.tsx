import { useRef } from 'react';
import { Check, TriangleAlert } from 'lucide-react';
import SoftPill from '../work-items/SoftPill';
import type { ImageRegistry } from './imageRegistriesApi';
import { nameOf } from './registryWords';

interface RowProps {
  row: ImageRegistry;
  isBusy: boolean;
  /** This visit's read answered, so a registry may be edited or deleted. */
  isCurrent: boolean;
  /** The registry that is being selected. */
  selectingId: string | null;
  /** `pressed` is gone when the registry is selected, and then the keyboard goes to `edit`. */
  onSelect: (row: ImageRegistry, pressed: HTMLElement, edit: HTMLElement | null) => void;
  onEdit: (row: ImageRegistry, opener: HTMLElement) => void;
  onDelete: (row: ImageRegistry) => void;
}

interface RegistriesTableProps extends Omit<RowProps, 'row'> {
  rows: ImageRegistry[];
}

/** Green only for a selected registry that can be used. */
function RegistryState({ row }: { row: ImageRegistry }) {
  if (row.secretSet !== true) {
    return (
      <>
        <SoftPill tone={row.selected === true ? 'good' : 'warn'} icon={<TriangleAlert size={12} aria-hidden="true" />}>
          {row.selected === true ? 'Selected, but not usable' : 'Not usable'}
        </SoftPill>
        <p className="factory-note">The saved secret or the address cannot be used. Press Edit and type them again.</p>
      </>
    );
  }
  return row.selected === true
    ? <SoftPill tone="good" icon={<Check size={12} aria-hidden="true" />}>Saves images here</SoftPill>
    : <SoftPill tone="muted">Not selected</SoftPill>;
}

function RowActions({ row, isBusy, isCurrent, selectingId, onSelect, onEdit, onDelete }: RowProps) {
  const name = nameOf(row);
  const isSelecting = selectingId === row.id;
  const edit = useRef<HTMLButtonElement>(null);
  return (
    <div className="prov-actions">
      {row.selected !== true && (
        <button type="button" className="btn-ghost sm" disabled={isBusy} onClick={e => onSelect(row, e.currentTarget, edit.current)}
          aria-label={isSelecting ? `Selecting… ${name}` : `Save images here: ${name}`}>
          {isSelecting ? 'Selecting…' : 'Save images here'}
        </button>
      )}
      <button ref={edit} type="button" className="btn-ghost sm" disabled={isBusy || !isCurrent} aria-label={`Edit ${name}`}
        onClick={e => onEdit(row, e.currentTarget)}>Edit</button>
      <button type="button" className="btn-ghost sm danger" disabled={isBusy || !isCurrent} aria-label={`Delete ${name}`}
        onClick={() => onDelete(row)}>Delete</button>
    </div>
  );
}

/** The saved registries, one row each. On a narrow screen a row becomes a block, so nothing scrolls sideways. */
export default function RegistriesTable({ rows, ...actions }: RegistriesTableProps) {
  return (
    <div className="prov-scroll">
      <table className="prov-table registry-table">
        <thead>
          <tr>
            <th scope="col">Registry</th>
            <th scope="col">Signs in as</th>
            <th scope="col">State</th>
            <th scope="col" aria-label="Actions"></th>
          </tr>
        </thead>
        <tbody>
          {rows.map(row => (
            <tr key={row.id}>
              <td className="registry-name"><span className="prov-name">{row.address}</span>{row.path && <div className="prov-sub">{row.path}</div>}</td>
              <td className="mono registry-user">{row.username}</td>
              <td><RegistryState row={row} /></td>
              <td className="cell-r"><RowActions row={row} {...actions} /></td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

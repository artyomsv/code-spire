import { wholeNumber, type ForgeApiAccount, type ForgeApiRequestType } from '../../forgeApiUsageApi';

/** The request types the block names before "Show all". */
export const TOP_TYPES = 5;

const nameOf = (type: ForgeApiRequestType): string => `${type.method} ${type.pathTemplate}`;
const totalOf = (type: ForgeApiRequestType): number =>
  Object.values(type.callsBySource).reduce((sum, calls) => sum + calls, 0);

/** The request types sent most, over all accounts, biggest first. A bar is a share of the biggest one. */
export function ForgeTopTypes({ types }: { types: ForgeApiRequestType[] }) {
  const top = [...types].sort((a, b) => totalOf(b) - totalOf(a)).slice(0, TOP_TYPES);
  const most = Math.max(1, ...top.map(totalOf));
  return (
    <ol className="db-forge-types" aria-label="Biggest request types">
      {top.map(type => (
        <li key={nameOf(type)} className="db-forge-line">
          <span className="mono db-forge-name" title={nameOf(type)}>{nameOf(type)}</span>
          <span className="db-forge-bar" aria-hidden="true"><span style={{ width: `${(totalOf(type) / most) * 100}%` }} /></span>
          <span className="mono db-forge-num">
            {wholeNumber(totalOf(type))}
            {type.limitedCalls > 0 && <span className="db-state-crit"> · {wholeNumber(type.limitedCalls)} limited</span>}
          </span>
        </li>
      ))}
    </ol>
  );
}

interface ForgeTypesColumnProps {
  types: ForgeApiRequestType[];
  period: string;
  isShowingAll: boolean;
  onToggle: () => void;
}

/** The right half of the block: the biggest request types under a head that opens and closes the table. */
export function ForgeTypesColumn({ types, period, isShowingAll, onToggle }: ForgeTypesColumnProps) {
  return (
    <div className="db-forge-col">
      <div className="db-card-head">
        <h3 className="db-h2">Biggest request types</h3>
        <span className="prov-sub">all accounts, {period}</span>
        <span className="db-spacer" />
        <button className="btn-ghost db-forge-all" type="button" aria-expanded={isShowingAll} onClick={onToggle}>
          {isShowingAll ? 'Hide the table' : `Show all ${types.length}`}
        </button>
      </div>
      <ForgeTopTypes types={types} />
    </div>
  );
}

interface ForgeTypeTableProps {
  accounts: ForgeApiAccount[];
  types: ForgeApiRequestType[];
  names: Map<string, string>;
}

/** Every request type, one column per account. A type an account never sent reads 0. */
export function ForgeTypeTable({ accounts, types, names }: ForgeTypeTableProps) {
  return (
    <div className="db-forge-table">
      <table className="prov-table">
        <thead>
          <tr>
            <th scope="col">Request type</th>
            {accounts.map(account => (
              <th key={account.source} scope="col" className="cell-r db-fit">{names.get(account.source)}</th>
            ))}
            <th scope="col" className="cell-r db-fit">Limited</th>
          </tr>
        </thead>
        <tbody>
          {types.map(type => (
            <tr key={nameOf(type)}>
              <td className="mono">{nameOf(type)}</td>
              {accounts.map(account => (
                <td key={account.source} className="cell-r mono">{wholeNumber(type.callsBySource[account.source] ?? 0)}</td>
              ))}
              <td className={`cell-r mono${type.limitedCalls > 0 ? ' db-state-crit' : ''}`}>{wholeNumber(type.limitedCalls)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

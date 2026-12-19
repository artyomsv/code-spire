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
            {accounts.map(a => <th key={a.source} scope="col" className="cell-r db-fit">{names.get(a.source)}</th>)}
            <th scope="col" className="cell-r db-fit">Limited</th>
          </tr>
        </thead>
        <tbody>
          {types.map(t => (
            <tr key={nameOf(t)}>
              <td className="mono">{nameOf(t)}</td>
              {accounts.map(a => (
                <td key={a.source} className="cell-r mono">{wholeNumber(t.callsBySource[a.source] ?? 0)}</td>
              ))}
              <td className={`cell-r mono${t.limitedCalls > 0 ? ' db-state-crit' : ''}`}>{wholeNumber(t.limitedCalls)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

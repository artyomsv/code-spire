interface PagerProps {
  /** The first row of this page, counted from 0. */
  offset: number;
  /** Rows a full page holds. */
  limit: number;
  /** Rows the filter and the search select, on every page together. */
  total: number;
  /** Rows on this page. */
  shown: number;
  onOffset: (offset: number) => void;
}

/** The one page control of a server-paged list (docs/WIDGETS.md, "A long list"). */
export default function Pager({ offset, limit, total, shown, onOffset }: PagerProps) {
  return (
    <div className="prov-actions pager" role="group" aria-label="Pages">
      <button className="btn-ghost" type="button" disabled={offset === 0} onClick={() => onOffset(Math.max(0, offset - limit))}>
        Previous page
      </button>
      <span className="prov-sub">{total === 0 ? '0 items' : `${offset + 1}–${offset + shown} of ${total}`}</span>
      <button className="btn-ghost" type="button" disabled={offset + shown >= total} onClick={() => onOffset(offset + limit)}>
        Next page
      </button>
    </div>
  );
}

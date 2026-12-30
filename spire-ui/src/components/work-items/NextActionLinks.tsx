import { Link } from 'react-router';
import { useMediaQuery } from '../../hooks/useMediaQuery';
import type { NextAction } from './workNavigation';

/** Wide enough for a decision beside the list it came from. A narrower window answers it on the item page. */
export const HAS_ROOM_FOR_DIALOG = '(min-width: 901px)';

interface Props {
  action: NextAction;
  /** Added to each name where the ticket is not beside the link, for example "ticket 42 in owner/repo". */
  ticket?: string;
}

/** What to do about an item. An open decision has two ways on a desktop: over the list, and on the item page. */
export default function NextActionLinks({ action, ticket }: Props) {
  const hasRoom = useMediaQuery(HAS_ROOM_FOR_DIALOG);
  const nameOf = (label: string) => ticket ? `${label}, ${ticket}` : undefined;
  const { label, to, page } = action;
  return <span className="next-links">
    <Link className="btn sm" to={page && !hasRoom ? page.to : to} aria-label={nameOf(label)}>{label}</Link>
    {page && hasRoom && <Link className="btn-ghost sm" to={page.to} aria-label={nameOf(page.label)}>{page.label}</Link>}
  </span>;
}

import { failureText } from './aiProvidersApi';

interface ReadErrorProps {
  what: string;
  /** What Retry reads again, when `what` alone does not tell two of them apart. */
  retryOf?: string;
  error: unknown;
  onRetry: () => void;
}

/** A failed read, with a retry. It never looks like an empty answer. */
export default function ReadError({ what, retryOf = what, error, onRetry }: ReadErrorProps) {
  return (
    <p className="prov-error ai-line" role="alert">
      Could not load {what}: {failureText(error)}{' '}
      <button className="btn-ghost sm" type="button" aria-label={`Retry loading ${retryOf}`} onClick={onRetry}>Retry</button>
    </p>
  );
}

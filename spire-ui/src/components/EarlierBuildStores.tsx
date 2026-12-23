import { useState } from 'react';
import { deleteBuildStore, type BuildStoreSetting, type EarlierPlace } from '../buildStoreApi';
import { formatEventTime } from '../format';
import ConfirmDialog from './ConfirmDialog';

interface Props {
  places: EarlierPlace[];
  busy: boolean;
  onDeleted: (left: BuildStoreSetting) => void;
}

const nameOf = (place: EarlierPlace) =>
  `bucket ${place.bucket}${place.path ? `, path ${place.path}` : ''} at ${place.endpoint}`;

/** The S3 places that were selected before. A finished build may still be in one, so only an admin removes one. */
export default function EarlierBuildStores({ places, busy, onDeleted }: Props) {
  const [asked, setAsked] = useState<EarlierPlace | null>(null);
  if (places.length === 0) return null;
  return (
    <section aria-label="Earlier S3 places">
      <p className="prov-sub">Earlier S3 places. They are kept with their keys, so a build that is in one can be read.</p>
      <ul>
        {places.map(place => (
          <li key={place.id}>
            <Uses place={place} />{' '}
            <button
              type="button"
              className="btn-ghost sm"
              aria-label={`Delete ${nameOf(place)}`}
              disabled={busy || place.waitingBuilds > 0}
              onClick={() => setAsked(place)}
            >
              Delete
            </button>
          </li>
        ))}
      </ul>
      {asked && <DeleteDialog place={asked} onDeleted={onDeleted} onClose={() => setAsked(null)} />}
    </section>
  );
}

/** An upload that the store did not confirm is not recorded, but its object may be there. */
function lastUse(place: EarlierPlace): string {
  if (place.newestKeptAt) return `Newest build kept there: ${formatEventTime(place.newestKeptAt)}.`;
  if (place.newestSentAt) {
    return `No build is recorded there, but a run that ended ${formatEventTime(place.newestSentAt)} may have left an object.`;
  }
  return 'No build was ever kept there.';
}

function Uses({ place }: { place: EarlierPlace }) {
  return (
    <span>
      S3, {nameOf(place)}.{' '}
      {place.waitingBuilds > 0
        ? `Builds of open work items that need it: ${place.waitingBuilds}. It can be deleted when they have ended.`
        : 'No open work item needs it.'}{' '}
      {lastUse(place)}
    </span>
  );
}

interface DeleteDialogProps {
  place: EarlierPlace;
  onDeleted: (left: BuildStoreSetting) => void;
  onClose: () => void;
}

function DeleteDialog({ place, onDeleted, onClose }: DeleteDialogProps) {
  return (
    <ConfirmDialog
      title="Delete this S3 place?"
      message={
        <>
          <p>S3, {nameOf(place)}. Its keys are deleted too. The bucket and what is in it stay.</p>
          {(place.newestKeptAt || place.newestSentAt) && (
            <p>
              {lastUse(place)} The run worker starts to delete the object of a work item <code>SPIRE_RUN_HELD_RETENTION</code>{' '}
              after that item ended, 7 days by default. With 0 it deletes none. Look into the bucket first: what is there
              when the keys are deleted stays there.
            </p>
          )}
        </>
      }
      confirmLabel="Delete"
      busyLabel="Deleting…"
      danger
      onConfirm={async () => onDeleted(await deleteBuildStore(place.id))}
      onClose={onClose}
    />
  );
}

/** Observed facts of a build that is held for delivery. Absent on standalone runs and older servers. */
export interface RunPublication {
  workItemId: string;
  checkpointHead: string | null;
  readyAt: string | null;
  activeWallSeconds: number | null;
  /** The plan step a run built, 0-based; null or absent for any other build. */
  stepIndex?: number | null;
  stepTotal?: number | null;
  /** DISK or STORE. Null until the build is finished, and for a plan step that committed nothing. */
  heldIn?: string | null;
  /** One word for why the build is on a disk although S3 was selected. */
  heldWhy?: string | null;
  /** The host of that disk, as its run worker names it. Null when it did not say, and for a build in a store. */
  heldHost?: string | null;
}

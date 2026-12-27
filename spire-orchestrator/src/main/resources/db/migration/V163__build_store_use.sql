-- A finished build can be in a build store (artyomsv/code-spire#674): who used which store, and a store that an admin
-- deletes.

-- deleted_at: an admin deleted this earlier place. The row stays without its keys, so that each run worker can be told
--   to forget them.
ALTER TABLE build_store
    ADD COLUMN deleted_at TIMESTAMPTZ,
    ALTER COLUMN access_key_enc DROP NOT NULL,
    ALTER COLUMN secret_key_enc DROP NOT NULL,
    ADD CONSTRAINT build_store_keys CHECK ((deleted_at IS NULL) = (access_key_enc IS NOT NULL)
        AND (deleted_at IS NULL) = (secret_key_enc IS NOT NULL)),
    DROP CONSTRAINT build_store_endpoint_bucket_path_prefix_key;

-- A deleted place that is saved again is a new row with a new id.
CREATE UNIQUE INDEX build_store_place ON build_store (endpoint, bucket, path_prefix) WHERE deleted_at IS NULL;

-- asked_store_id: the store that was selected when the build was sent, so it is not deleted under a build that still runs.
-- held_in and the rest: where the run worker says it kept the finished build; NONE for a plan step that committed nothing.
--   held_why is why it is on a disk although a store was selected. It is set at the start when the saved keys of the store
--   could not be read, so that the build was sent without it. No foreign keys: these ids come back in a message.
ALTER TABLE factory_run
    ADD COLUMN asked_store_id UUID,
    ADD COLUMN held_in TEXT CHECK (held_in IN ('DISK', 'STORE', 'NONE')),
    ADD COLUMN held_store_id UUID,
    ADD COLUMN held_host TEXT,
    ADD COLUMN held_why TEXT,
    ADD CONSTRAINT factory_run_held_store CHECK ((held_in IS NOT DISTINCT FROM 'STORE') = (held_store_id IS NOT NULL));

CREATE INDEX factory_run_held_store_idx ON factory_run (held_store_id) WHERE held_store_id IS NOT NULL;
CREATE INDEX factory_run_asked_store_idx ON factory_run (asked_store_id) WHERE asked_store_id IS NOT NULL;

-- A delivery whose build store gives no answer is not looked at again before this time, so it holds back no other one.
ALTER TABLE work_delivery_effect ADD COLUMN not_before TIMESTAMPTZ;

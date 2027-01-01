-- Whether the run worker of this check must make images. The order of the queue and the line on the screen read it: the item's
-- history says it too, but that is encrypted, and a row must not need it. No older row has a check with tools.
ALTER TABLE work_verify_effect ADD COLUMN needs_images BOOLEAN NOT NULL DEFAULT false;

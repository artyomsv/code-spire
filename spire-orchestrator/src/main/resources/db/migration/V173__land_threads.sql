-- The review threads approving a land gate resolves (artyomsv/code-spire#655).
--
-- work_item_gate.land_threads is written once, when a land gate opens: the reviewer bot's open threads whose findings do
-- not block, as the decision lists them. NULL means that no list was recorded (every gate opened before this change, or a
-- review that could not be read), and approving such a gate resolves nothing. The approval copies the list to its land
-- row, so a review that runs in between can never add a thread the decision did not show.
--
-- Both tables notify the work-item feed on any changed column (V104).
ALTER TABLE work_item_gate ADD COLUMN land_threads JSONB;

ALTER TABLE work_land_effect
    ADD COLUMN land_threads JSONB,
    -- When the listed threads were answered; NULL until then. The merge waits for it.
    ADD COLUMN threads_settled_at TIMESTAMPTZ,
    -- The references of the threads this attempt resolved; the item's next land gate leaves them out of its list.
    ADD COLUMN threads_resolved TEXT[] NOT NULL DEFAULT '{}',
    -- Since when answering them fails, apart from failing_since, which an earlier outage can have set.
    ADD COLUMN threads_failing_since TIMESTAMPTZ;

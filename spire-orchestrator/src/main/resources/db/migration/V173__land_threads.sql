-- The review threads approving a land gate resolves (artyomsv/code-spire#655).
--
-- work_item_gate.land_threads is written once, when a land gate opens: the reviewer bot's open threads whose findings do
-- not block, as the decision lists them. It is encrypted, because it names the place and the severity of open findings.
-- NULL means that no list was recorded (every gate opened before this change, or a review that could not be read), and
-- approving such a gate resolves nothing. An approval on the dashboard copies the list to its land row, so a review that
-- runs in between can never add a thread the decision did not show.
ALTER TABLE work_item_gate ADD COLUMN land_threads BYTEA;

ALTER TABLE work_land_effect
    ADD COLUMN land_threads BYTEA,
    -- When the listed threads were answered; NULL until then. The merge waits for it.
    ADD COLUMN threads_settled_at TIMESTAMPTZ,
    -- The references of the threads this attempt resolved; the item's next land gate leaves them out of its list.
    ADD COLUMN threads_resolved TEXT[] NOT NULL DEFAULT '{}',
    -- Since when answering them fails, apart from failing_since, which an earlier outage can have set.
    ADD COLUMN threads_failing_since TIMESTAMPTZ,
    -- The pass that may write on the threads, and until when: two instances never answer them at once.
    ADD COLUMN threads_claim UUID,
    ADD COLUMN threads_claimed_until TIMESTAMPTZ;

-- V104's trigger, and the claim beside its bookkeeping columns: a pass takes the claim again before each write, and no
-- screen shows it. The other new columns notify the work-item feed, as any column of the two tables does.
DROP TRIGGER work_item_changed_work_land_effect_update ON work_land_effect;
CREATE TRIGGER work_item_changed_work_land_effect_update AFTER UPDATE ON work_land_effect FOR EACH ROW
    WHEN (to_jsonb(OLD) - '{next_check_at,updated_at,threads_claim,threads_claimed_until}'::text[]
        IS DISTINCT FROM to_jsonb(NEW) - '{next_check_at,updated_at,threads_claim,threads_claimed_until}'::text[])
    EXECUTE FUNCTION notify_work_item_changed('work_item_id');

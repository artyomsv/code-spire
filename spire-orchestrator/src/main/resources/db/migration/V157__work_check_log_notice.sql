-- Some logs of a head's failed checks are longer than the CI log limit (Settings -> General), so a check repair read only
-- their ends (artyomsv/code-spire#663). One row for each item and generation: the latest read, removed when every log fits.
-- Sizes only, never a check name or log text. largest_bytes is null when the forge does not say how large the log is.
CREATE TABLE work_check_log_notice (
    work_item_id  TEXT        NOT NULL,
    generation    BIGINT      NOT NULL,
    head_commit   TEXT        NOT NULL,
    limit_kib     INT         NOT NULL,
    logs          INT         NOT NULL,
    oversized     INT         NOT NULL CHECK (oversized BETWEEN 1 AND logs),
    largest_bytes BIGINT,
    read_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (work_item_id, generation)
);

CREATE TRIGGER work_item_changed_work_check_log_notice AFTER INSERT OR UPDATE OR DELETE ON work_check_log_notice
    FOR EACH ROW EXECUTE FUNCTION notify_work_item_changed('work_item_id');

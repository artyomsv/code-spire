-- Completed items have no retry request, but a close still invalidates an in-flight restart.
CREATE TABLE work_ticket_close_observation (
    work_item_id TEXT PRIMARY KEY REFERENCES work_item(id) ON DELETE CASCADE,
    token UUID NOT NULL
);

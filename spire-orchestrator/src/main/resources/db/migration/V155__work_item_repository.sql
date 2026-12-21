-- One repository's work item page, total and status counts, without reading every other repository's items.
CREATE INDEX work_item_repository ON work_item (repository_id, updated_at DESC, id);

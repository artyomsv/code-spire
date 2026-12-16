-- The newest release each operator has seen in the dashboard's "What's new" dialog or its changelog
-- page. NULL until the dashboard first records one: an operator with no marker is shown nothing and
-- gets the newest release written at once, so nobody is handed the whole history.
--
-- A display marker only. It grants nothing and is never read by anything but the dashboard.
ALTER TABLE operator_seen ADD COLUMN changelog_seen_version VARCHAR(32);

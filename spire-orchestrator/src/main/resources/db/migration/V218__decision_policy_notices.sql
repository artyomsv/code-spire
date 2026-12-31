-- Every change of ceiling or mapping advances this row in the same transaction.
CREATE TRIGGER work_item_changed_work_repository_policy
    AFTER INSERT OR UPDATE OR DELETE ON work_repository_policy
    FOR EACH ROW EXECUTE FUNCTION notify_work_items_changed();

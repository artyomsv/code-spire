-- Delivered pull requests still need tracker activity after publication ends.
CREATE INDEX work_delivery_activity ON work_delivery_effect (work_item_id, generation)
    WHERE state <> 'refused';

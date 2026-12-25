-- Why a permit came to nothing (artyomsv/code-spire#676). Null: the build store gave no answer, and so it was for every row of
-- an older worker. Else the cause that the report names: the publisher could not be made ready, and the store is not to blame.
-- It is kept because a report is sent until the broker has it.
ALTER TABLE runworker.work_publication_declined ADD COLUMN cause TEXT;

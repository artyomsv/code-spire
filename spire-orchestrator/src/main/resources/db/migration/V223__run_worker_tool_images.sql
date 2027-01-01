-- How a run worker makes the image of a check that has tools. Null: an older worker does not say. It cannot make one, and it
-- would run the check in the agent image.
ALTER TABLE run_worker ADD COLUMN tool_images TEXT CHECK (tool_images IN ('LOCAL', 'REGISTRY_REQUIRED'));

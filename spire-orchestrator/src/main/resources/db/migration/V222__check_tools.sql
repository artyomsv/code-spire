-- The tools of each check command of a build setup, as ids of the tool catalog
-- (docs/superpowers/specs/2026-12-30-verify-tool-blocks-design.md): a list of lists, one for each command, in the same order.
--
-- '[]' is "no check has tools", so an upgrade changes nothing. Any other value has one list for each command, or a check
-- would run with the tools of another one.
ALTER TABLE repository_build_defaults
    ADD COLUMN verify_tools JSONB NOT NULL DEFAULT '[]'
        CHECK (jsonb_array_length(verify_tools) IN (0, cardinality(verify_commands)));

-- The agent image a repository's builds run in, by the name the deployment lists it under
-- (SPIRE_FACTORY_TOOLCHAIN_IMAGES, artyomsv/code-spire#634): the harness's own image with a toolchain added.
--
-- NULL is the harness's own image, so an upgrade changes nothing. The name is stored, never the image reference: what a
-- name means belongs to the deployment, and a name it no longer lists is refused when a build is prepared or started.
ALTER TABLE repository_build_defaults
    ADD COLUMN toolchain TEXT CHECK (toolchain ~ '^[a-z][a-z0-9-]{0,39}$');

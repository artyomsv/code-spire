-- The operator SCM sign-in was removed (ADR-028, withdrawn 2026-12-14), and with it the only screen and endpoint that
-- could delete an OAuth application. A client secret that nothing reads and nobody can see must not stay at rest, so
-- the rows go. The tables stay, empty, and operator_identity keeps its rows: it holds no credential.
DELETE FROM scm_oauth_app;
DELETE FROM oauth_connect_state;

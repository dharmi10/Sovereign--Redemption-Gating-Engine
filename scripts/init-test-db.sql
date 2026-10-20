-- Runs once, when the compose database volume is first created.
--
-- The integration suite truncates every table before each test — it has to, because a test that
-- inherits another test's rows is not a test. That is safe against a database nobody else is
-- using, and destructive against the one `docker compose up` has the service running on.
--
-- Both are reachable on the same published port, so pointing SOVEREIGN_TEST_DB_URL at the
-- service's own database silently wipes whatever the walkthrough just set up, and the failure
-- shows up much later as a 404 on a period that definitely existed.
--
-- So the suite gets its own database on the same server. Same instance, same port, same
-- credentials, no second container to start — and nothing the suite truncates belongs to anyone.
create database sovereign_test owner sovereign;

comment on database sovereign_test is
    'Scratch database for the integration suite, which truncates every table before each test';

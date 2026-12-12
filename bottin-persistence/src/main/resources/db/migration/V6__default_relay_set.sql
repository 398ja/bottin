-- The NIP-65 relay set (imani-support-agent#29). default_relays_json stays the
-- list of URLs every existing reader already parses; the markers and the
-- version ride alongside it so that no reader of the old column breaks.
--
-- A URL with no marker is read and write, which is what every relay already in
-- default_relays_json has meant until now.

ALTER TABLE settings ADD COLUMN default_relay_markers_json TEXT NOT NULL DEFAULT '{}';
ALTER TABLE settings ADD COLUMN default_relays_version BIGINT NOT NULL DEFAULT 0;

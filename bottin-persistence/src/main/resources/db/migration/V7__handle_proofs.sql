-- Custody Phase 3, item 16 (K2): handles are bound to kind-30078 claims the key signs.
--
-- claim_event: the signed genesis claim (NIP-01 JSON) for the record, NULL for a
-- grandfathered handle registered before claims existed.
ALTER TABLE nip05_records ADD COLUMN claim_event TEXT;

-- Append-only log of every verified proof applied to a handle: claims, handovers,
-- cancellations and releases. No foreign key, so a release (which deletes the
-- record) keeps the history that led to it. Rows are never updated or deleted.
CREATE TABLE nip05_record_history (
    id         BIGSERIAL PRIMARY KEY,
    record_id  BIGINT       NOT NULL,
    handle     VARCHAR(512) NOT NULL,
    kind       VARCHAR(16)  NOT NULL,
    event_json TEXT         NOT NULL,
    applied_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_nip05_record_history_record ON nip05_record_history(record_id, id);

-- Handles released by their key (matches imani-gateway-core#205). A retired name
-- cannot be registered again while bottin.records.signature-mode=enforce.
CREATE TABLE retired_handles (
    handle     VARCHAR(512) PRIMARY KEY,
    retired_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

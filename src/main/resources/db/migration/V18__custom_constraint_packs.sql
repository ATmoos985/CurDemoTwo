CREATE TABLE IF NOT EXISTS custom_constraint_pack (
    pack_id VARCHAR(64) NOT NULL PRIMARY KEY,
    name VARCHAR(128) NOT NULL,
    description VARCHAR(512) NOT NULL,
    supported_modes_json TEXT NOT NULL,
    pack_json TEXT NOT NULL,
    created_by VARCHAR(64),
    created_at BIGINT NOT NULL,
    updated_by VARCHAR(64),
    updated_at BIGINT NOT NULL
);

CREATE INDEX idx_custom_constraint_pack_updated ON custom_constraint_pack (updated_at);

CREATE TABLE saas_tenant (
    id VARCHAR(64) PRIMARY KEY,
    name VARCHAR(128) NOT NULL,
    industry_pack_id VARCHAR(64),
    plan_tier VARCHAR(32) NOT NULL DEFAULT 'FREE',
    status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    created_at BIGINT NOT NULL,
    updated_at BIGINT NOT NULL
);

INSERT INTO saas_tenant (id, name, industry_pack_id, plan_tier, status, created_at, updated_at)
VALUES ('default', '默认工作区', NULL, 'ENTERPRISE', 'ACTIVE', 0, 0);

CREATE TABLE saas_tenant_membership (
    tenant_id VARCHAR(64) NOT NULL,
    username VARCHAR(64) NOT NULL,
    role VARCHAR(32) NOT NULL,
    roles_json LONGTEXT,
    permissions_json LONGTEXT,
    joined_at BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, username)
);
CREATE INDEX idx_stm_user ON saas_tenant_membership(username, tenant_id);

INSERT INTO saas_tenant_membership (tenant_id, username, role, roles_json, permissions_json, joined_at)
SELECT 'default', username, role, roles_json, permissions_json, created_at
FROM sys_user;

CREATE TABLE saas_tenant_invite (
    invite_code VARCHAR(128) PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    role VARCHAR(32) NOT NULL,
    invited_by VARCHAR(64) NOT NULL,
    email_hint VARCHAR(128),
    expires_at BIGINT NOT NULL,
    used_by VARCHAR(64),
    used_at BIGINT,
    created_at BIGINT NOT NULL
);
CREATE INDEX idx_sti_tenant ON saas_tenant_invite(tenant_id, expires_at);

CREATE TABLE sys_refresh_token (
    token_hash VARCHAR(128) PRIMARY KEY,
    jti VARCHAR(128) NOT NULL,
    username VARCHAR(64) NOT NULL,
    tenant_id VARCHAR(64) NOT NULL,
    token_version BIGINT NOT NULL,
    issued_at BIGINT NOT NULL,
    expires_at BIGINT NOT NULL,
    revoked_at BIGINT,
    replaced_by_hash VARCHAR(128)
);
CREATE INDEX idx_srt_user ON sys_refresh_token(username, expires_at);

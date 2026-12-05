-- V22: SaaS 剩余多租户隔离补全（兼容 MySQL 8.4 与 H2 MODE=MySQL，严禁使用 ADD COLUMN IF NOT EXISTS）
-- 说明：
-- 1. workbench_scheme_draft 与 optimization_job 的 tenant_id 列及租户索引已在 V21 落地，此处绝不重复添加；
--    补充将 workbench_scheme_draft 主键升级为 (tenant_id, id)，以支持不同租户复用相同 draftId。
-- 2. operation_audit_log 与 sys_agent_credential 补充 tenant_id 及租户前缀索引。
-- 3. integration_delivery 通过标准建新表-迁移-删旧表-重命名升级为 (tenant_id, consumer_id) 复合主键。

-- ==================== 1. 操作审计与 Agent 凭据租户列与索引 ====================

ALTER TABLE operation_audit_log ADD COLUMN tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';
CREATE INDEX idx_audit_tenant_time ON operation_audit_log(tenant_id, occurred_at);

ALTER TABLE sys_agent_credential ADD COLUMN tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';
CREATE INDEX idx_agent_tenant_enabled ON sys_agent_credential(tenant_id, enabled);

-- ==================== 2. 工作台草案表复合主键升级 ====================

ALTER TABLE workbench_scheme_draft DROP PRIMARY KEY;
ALTER TABLE workbench_scheme_draft ADD PRIMARY KEY (tenant_id, id);

-- ==================== 3. 外部集成投递游标表重建为 (tenant_id, consumer_id) ====================

CREATE TABLE integration_delivery_v22 (
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    consumer_id VARCHAR(128) NOT NULL,
    version BIGINT NOT NULL,
    data_json LONGTEXT NOT NULL,
    PRIMARY KEY (tenant_id, consumer_id)
);
INSERT INTO integration_delivery_v22 (tenant_id, consumer_id, version, data_json)
SELECT 'default', consumer_id, version, data_json
FROM integration_delivery;
DROP TABLE integration_delivery;
ALTER TABLE integration_delivery_v22 RENAME TO integration_delivery;

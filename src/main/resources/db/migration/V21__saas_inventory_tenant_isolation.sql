-- V21: SaaS 多租户库存与业务聚合隔离（兼容 MySQL 8.4 与 H2 MODE=MySQL，严禁使用 ADD COLUMN IF NOT EXISTS）
-- 说明：
-- 1. default 租户继续沿用 cutdemo_revision(id = 1) 以 100% 兼容存量代码与直接 SQL 夹具；
--    非 default 租户使用 saas_tenant_revision(tenant_id)。
-- 2. 含匿名内联 UNIQUE 约束的 9 张表（execution_order / inventory_ledger / inventory_outbox /
--    inventory_transfer / inventory_count / quality_release_document / inventory_receipt_document /
--    material_issue_document / inventory_batch_import）通过标准建新表-迁移-删旧表-重命名完成重建，
--    在 MySQL 8.4 与 H2 2.x MODE=MySQL 下均可无差别替换全局 UNIQUE 为复合唯一 (tenant_id, ...)。

CREATE TABLE saas_tenant_revision (
    tenant_id VARCHAR(64) PRIMARY KEY,
    revision BIGINT NOT NULL,
    remnant_seq INTEGER NOT NULL,
    defect_seq INTEGER NOT NULL
);

-- ==================== 1. 核心库存与排程聚合表（加 tenant_id + 复合主键 + 租户前缀索引） ====================

ALTER TABLE mother_roll ADD COLUMN tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE mother_roll DROP PRIMARY KEY;
ALTER TABLE mother_roll ADD PRIMARY KEY (tenant_id, id);
CREATE INDEX idx_mr_tenant_sort ON mother_roll(tenant_id, sort_order);
CREATE INDEX idx_mr_tenant_rem ON mother_roll(tenant_id, remaining_mm);
CREATE INDEX idx_mr_tenant_scrap_key ON mother_roll(tenant_id, scrap_idempotency_key);

ALTER TABLE remnant_stock ADD COLUMN tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE remnant_stock DROP PRIMARY KEY;
ALTER TABLE remnant_stock ADD PRIMARY KEY (tenant_id, id);
CREATE INDEX idx_rs_tenant_sort ON remnant_stock(tenant_id, sort_order);
CREATE INDEX idx_rs_tenant_status ON remnant_stock(tenant_id, status);
CREATE INDEX idx_rs_tenant_source ON remnant_stock(tenant_id, source_roll_id);
CREATE INDEX idx_rs_tenant_parent ON remnant_stock(tenant_id, parent_remnant_id);

ALTER TABLE cutting_task ADD COLUMN tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE cutting_task DROP PRIMARY KEY;
ALTER TABLE cutting_task ADD PRIMARY KEY (tenant_id, id);
CREATE INDEX idx_ct_tenant_sort ON cutting_task(tenant_id, sort_order);
CREATE INDEX idx_ct_tenant_ext_ref ON cutting_task(tenant_id, external_ref);
CREATE INDEX idx_ct_tenant_replenish ON cutting_task(tenant_id, replenish_idempotency_key);

ALTER TABLE cutting_plan ADD COLUMN tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE cutting_plan DROP PRIMARY KEY;
ALTER TABLE cutting_plan ADD PRIMARY KEY (tenant_id, id);
CREATE INDEX idx_cp_tenant_status_sort ON cutting_plan(tenant_id, status, sort_order);
CREATE INDEX idx_cp_tenant_task ON cutting_plan(tenant_id, task_id, status);

ALTER TABLE cut_report ADD COLUMN tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE cut_report DROP PRIMARY KEY;
ALTER TABLE cut_report ADD PRIMARY KEY (tenant_id, id);
CREATE INDEX idx_cr_tenant_status_sort ON cut_report(tenant_id, status, sort_order);
CREATE INDEX idx_cr_tenant_task ON cut_report(tenant_id, task_id);
CREATE INDEX idx_cr_tenant_roll ON cut_report(tenant_id, roll_id);

ALTER TABLE demand_template ADD COLUMN tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE demand_template DROP PRIMARY KEY;
ALTER TABLE demand_template ADD PRIMARY KEY (tenant_id, id);
CREATE INDEX idx_dt_tenant_sort ON demand_template(tenant_id, sort_order);

ALTER TABLE scheduling_scheme ADD COLUMN tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE scheduling_scheme DROP PRIMARY KEY;
ALTER TABLE scheduling_scheme ADD PRIMARY KEY (tenant_id, id);
CREATE INDEX idx_ss_tenant_state_sort ON scheduling_scheme(tenant_id, state, sort_order);
CREATE INDEX idx_ss_tenant_task ON scheduling_scheme(tenant_id, task_id, state);
CREATE INDEX idx_ss_tenant_roll ON scheduling_scheme(tenant_id, roll_id, state);
CREATE INDEX idx_ss_tenant_idem ON scheduling_scheme(tenant_id, idempotency_key);
CREATE INDEX idx_ss_tenant_mes ON scheduling_scheme(tenant_id, mes_receipt_no);

ALTER TABLE custom_constraint_pack ADD COLUMN tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE custom_constraint_pack DROP PRIMARY KEY;
ALTER TABLE custom_constraint_pack ADD PRIMARY KEY (tenant_id, pack_id);
CREATE INDEX idx_ccp_tenant_updated ON custom_constraint_pack(tenant_id, updated_at);

ALTER TABLE workbench_scheme_draft ADD COLUMN tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';
CREATE INDEX idx_wbsd_tenant_status ON workbench_scheme_draft(tenant_id, status, expires_at);
CREATE INDEX idx_wbsd_tenant_task ON workbench_scheme_draft(tenant_id, task_id, issued_at);

ALTER TABLE optimization_job ADD COLUMN tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';
CREATE INDEX idx_opt_job_tenant_state ON optimization_job(tenant_id, state, created_at);

-- ==================== 2. 6 张二级关联索引表（加 tenant_id + 复合主键 + 租户前缀索引） ====================

ALTER TABLE cut_report_task_link ADD COLUMN tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE cut_report_task_link DROP PRIMARY KEY;
ALTER TABLE cut_report_task_link ADD PRIMARY KEY (tenant_id, report_id, task_id);
CREATE INDEX idx_crtl_tenant_task ON cut_report_task_link(tenant_id, task_id, report_id);

ALTER TABLE inventory_transfer_material_link ADD COLUMN tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE inventory_transfer_material_link DROP PRIMARY KEY;
ALTER TABLE inventory_transfer_material_link ADD PRIMARY KEY (tenant_id, transfer_id, material_type, material_id);
CREATE INDEX idx_itml_tenant_mat ON inventory_transfer_material_link(tenant_id, material_type, material_id);

ALTER TABLE inventory_count_material_link ADD COLUMN tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE inventory_count_material_link DROP PRIMARY KEY;
ALTER TABLE inventory_count_material_link ADD PRIMARY KEY (tenant_id, count_id, material_type, material_id);
CREATE INDEX idx_icml_tenant_mat ON inventory_count_material_link(tenant_id, material_type, material_id, inventory_revision);

ALTER TABLE inventory_receipt_roll_link ADD COLUMN tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE inventory_receipt_roll_link DROP PRIMARY KEY;
ALTER TABLE inventory_receipt_roll_link ADD PRIMARY KEY (tenant_id, receipt_id, roll_id);
CREATE INDEX idx_irrl_tenant_roll ON inventory_receipt_roll_link(tenant_id, roll_id);

ALTER TABLE scheduling_scheme_plan_link ADD COLUMN tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE scheduling_scheme_plan_link DROP PRIMARY KEY;
ALTER TABLE scheduling_scheme_plan_link ADD PRIMARY KEY (tenant_id, scheme_id, plan_id);
CREATE INDEX idx_sspl_tenant_plan ON scheduling_scheme_plan_link(tenant_id, plan_id, scheme_id);

ALTER TABLE scheduling_scheme_task_link ADD COLUMN tenant_id VARCHAR(64) NOT NULL DEFAULT 'default';
ALTER TABLE scheduling_scheme_task_link DROP PRIMARY KEY;
ALTER TABLE scheduling_scheme_task_link ADD PRIMARY KEY (tenant_id, scheme_id, task_id);
CREATE INDEX idx_sstl_tenant_task ON scheduling_scheme_task_link(tenant_id, task_id, scheme_id);

-- ==================== 3. 9 张含全局 UNIQUE 约束表重建为 (tenant_id, ...) 复合唯一 ====================

CREATE TABLE execution_order_v21 (
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    id VARCHAR(128) NOT NULL,
    sort_order BIGINT NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    plan_id VARCHAR(128) NOT NULL,
    task_id VARCHAR(128) NOT NULL,
    material_type VARCHAR(16) NOT NULL,
    material_id VARCHAR(128) NOT NULL,
    state VARCHAR(32) NOT NULL,
    version BIGINT NOT NULL,
    expires_at BIGINT,
    data_json LONGTEXT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_execution_order_tenant_idem UNIQUE (tenant_id, idempotency_key)
);
INSERT INTO execution_order_v21 (
    tenant_id, id, sort_order, idempotency_key, plan_id, task_id,
    material_type, material_id, state, version, expires_at, data_json
)
SELECT 'default', id, sort_order, idempotency_key, plan_id, task_id,
       material_type, material_id, state, version, expires_at, data_json
FROM execution_order;
DROP TABLE execution_order;
ALTER TABLE execution_order_v21 RENAME TO execution_order;
CREATE INDEX idx_execution_material ON execution_order(tenant_id, material_type, material_id, state);
CREATE INDEX idx_execution_task ON execution_order(tenant_id, task_id, state);
CREATE INDEX idx_execution_plan ON execution_order(tenant_id, plan_id);
CREATE INDEX idx_exec_state_sort ON execution_order(tenant_id, state, sort_order);

CREATE TABLE inventory_ledger_v21 (
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    id VARCHAR(128) NOT NULL,
    entry_sequence BIGINT NOT NULL,
    transaction_id VARCHAR(128) NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    aggregate_type VARCHAR(32) NOT NULL,
    aggregate_id VARCHAR(256) NOT NULL,
    occurred_at BIGINT NOT NULL,
    data_json LONGTEXT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_inventory_ledger_tenant_seq UNIQUE (tenant_id, entry_sequence)
);
INSERT INTO inventory_ledger_v21 (
    tenant_id, id, entry_sequence, transaction_id, event_type,
    aggregate_type, aggregate_id, occurred_at, data_json
)
SELECT 'default', id, entry_sequence, transaction_id, event_type,
       aggregate_type, aggregate_id, occurred_at, data_json
FROM inventory_ledger;
DROP TABLE inventory_ledger;
ALTER TABLE inventory_ledger_v21 RENAME TO inventory_ledger;
CREATE INDEX idx_ledger_aggregate ON inventory_ledger(tenant_id, aggregate_type, aggregate_id, entry_sequence);
CREATE INDEX idx_ledger_transaction ON inventory_ledger(tenant_id, transaction_id);

CREATE TABLE inventory_outbox_v21 (
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    id VARCHAR(128) NOT NULL,
    event_sequence BIGINT NOT NULL,
    inventory_revision BIGINT NOT NULL,
    data_json LONGTEXT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_inventory_outbox_tenant_seq UNIQUE (tenant_id, event_sequence)
);
INSERT INTO inventory_outbox_v21 (tenant_id, id, event_sequence, inventory_revision, data_json)
SELECT 'default', id, event_sequence, inventory_revision, data_json
FROM inventory_outbox;
DROP TABLE inventory_outbox;
ALTER TABLE inventory_outbox_v21 RENAME TO inventory_outbox;

CREATE TABLE inventory_transfer_v21 (
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    id VARCHAR(128) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    posted_at BIGINT NOT NULL,
    inventory_revision BIGINT NOT NULL,
    data_json LONGTEXT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_inventory_transfer_tenant_idem UNIQUE (tenant_id, idempotency_key)
);
INSERT INTO inventory_transfer_v21 (tenant_id, id, idempotency_key, posted_at, inventory_revision, data_json)
SELECT 'default', id, idempotency_key, posted_at, inventory_revision, data_json
FROM inventory_transfer;
DROP TABLE inventory_transfer;
ALTER TABLE inventory_transfer_v21 RENAME TO inventory_transfer;
CREATE INDEX idx_transfer_rev_id ON inventory_transfer(tenant_id, inventory_revision, id);

CREATE TABLE inventory_count_v21 (
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    id VARCHAR(128) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    posted_at BIGINT NOT NULL,
    inventory_revision BIGINT NOT NULL,
    data_json LONGTEXT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_inventory_count_tenant_idem UNIQUE (tenant_id, idempotency_key)
);
INSERT INTO inventory_count_v21 (tenant_id, id, idempotency_key, posted_at, inventory_revision, data_json)
SELECT 'default', id, idempotency_key, posted_at, inventory_revision, data_json
FROM inventory_count;
DROP TABLE inventory_count;
ALTER TABLE inventory_count_v21 RENAME TO inventory_count;
CREATE INDEX idx_count_rev_id ON inventory_count(tenant_id, inventory_revision, id);

CREATE TABLE quality_release_document_v21 (
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    id VARCHAR(128) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    remnant_id VARCHAR(128) NOT NULL,
    decision VARCHAR(32) NOT NULL,
    posted_at BIGINT NOT NULL,
    inventory_revision BIGINT NOT NULL,
    data_json LONGTEXT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_qrel_tenant_idem UNIQUE (tenant_id, idempotency_key)
);
INSERT INTO quality_release_document_v21 (
    tenant_id, id, idempotency_key, remnant_id, decision, posted_at, inventory_revision, data_json
)
SELECT 'default', id, idempotency_key, remnant_id, decision, posted_at, inventory_revision, data_json
FROM quality_release_document;
DROP TABLE quality_release_document;
ALTER TABLE quality_release_document_v21 RENAME TO quality_release_document;
CREATE INDEX idx_quality_release_remnant ON quality_release_document(tenant_id, remnant_id);
CREATE INDEX idx_qrel_rev_id ON quality_release_document(tenant_id, inventory_revision, id);

CREATE TABLE inventory_receipt_document_v21 (
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    id VARCHAR(128) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    supplier_name VARCHAR(255) NOT NULL,
    delivery_note_no VARCHAR(128) NOT NULL,
    posted_at BIGINT NOT NULL,
    inventory_revision BIGINT NOT NULL,
    data_json LONGTEXT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_ircv_tenant_idem UNIQUE (tenant_id, idempotency_key)
);
INSERT INTO inventory_receipt_document_v21 (
    tenant_id, id, idempotency_key, supplier_name, delivery_note_no, posted_at, inventory_revision, data_json
)
SELECT 'default', id, idempotency_key, supplier_name, delivery_note_no, posted_at, inventory_revision, data_json
FROM inventory_receipt_document;
DROP TABLE inventory_receipt_document;
ALTER TABLE inventory_receipt_document_v21 RENAME TO inventory_receipt_document;
CREATE INDEX idx_inventory_receipt_delivery ON inventory_receipt_document(tenant_id, delivery_note_no);
CREATE INDEX idx_ircv_rev_id ON inventory_receipt_document(tenant_id, inventory_revision, id);

CREATE TABLE material_issue_document_v21 (
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    id VARCHAR(128) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    direction VARCHAR(32) NOT NULL,
    roll_id VARCHAR(128) NOT NULL,
    machine_id VARCHAR(128),
    posted_at BIGINT NOT NULL,
    inventory_revision BIGINT NOT NULL,
    data_json LONGTEXT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_miss_tenant_idem UNIQUE (tenant_id, idempotency_key)
);
INSERT INTO material_issue_document_v21 (
    tenant_id, id, idempotency_key, direction, roll_id, machine_id, posted_at, inventory_revision, data_json
)
SELECT 'default', id, idempotency_key, direction, roll_id, machine_id, posted_at, inventory_revision, data_json
FROM material_issue_document;
DROP TABLE material_issue_document;
ALTER TABLE material_issue_document_v21 RENAME TO material_issue_document;
CREATE INDEX idx_material_issue_roll ON material_issue_document(tenant_id, roll_id);
CREATE INDEX idx_miss_rev_id ON material_issue_document(tenant_id, inventory_revision, id);

CREATE TABLE inventory_batch_import_v21 (
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    id VARCHAR(128) NOT NULL,
    import_type VARCHAR(32) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    posted_at BIGINT NOT NULL,
    inventory_revision BIGINT NOT NULL,
    data_json LONGTEXT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_batch_import_tenant_idem UNIQUE (tenant_id, idempotency_key)
);
INSERT INTO inventory_batch_import_v21 (
    tenant_id, id, import_type, idempotency_key, request_hash, posted_at, inventory_revision, data_json
)
SELECT 'default', id, import_type, idempotency_key, request_hash, posted_at, inventory_revision, data_json
FROM inventory_batch_import;
DROP TABLE inventory_batch_import;
ALTER TABLE inventory_batch_import_v21 RENAME TO inventory_batch_import;
CREATE INDEX idx_batch_import_type_rev ON inventory_batch_import(tenant_id, import_type, inventory_revision);

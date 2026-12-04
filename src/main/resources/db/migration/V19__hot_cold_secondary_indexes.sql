-- V19: 热冷回源高频二级索引列与排程方案计划/任务关联表，消除对 data_json 的 LIKE 全表扫描

ALTER TABLE cutting_task ADD COLUMN external_ref VARCHAR(255);
ALTER TABLE cutting_task ADD COLUMN replenish_idempotency_key VARCHAR(255);
CREATE INDEX idx_task_external_ref ON cutting_task(external_ref);
CREATE INDEX idx_task_replenish_key ON cutting_task(replenish_idempotency_key);

ALTER TABLE scheduling_scheme ADD COLUMN idempotency_key VARCHAR(255);
ALTER TABLE scheduling_scheme ADD COLUMN mes_receipt_no VARCHAR(255);
CREATE INDEX idx_scheme_idempotency_key ON scheduling_scheme(idempotency_key);
CREATE INDEX idx_scheme_mes_receipt_no ON scheduling_scheme(mes_receipt_no);

ALTER TABLE mother_roll ADD COLUMN scrap_idempotency_key VARCHAR(255);
CREATE INDEX idx_roll_scrap_key ON mother_roll(scrap_idempotency_key);

CREATE TABLE scheduling_scheme_plan_link (
    scheme_id VARCHAR(128) NOT NULL,
    plan_id VARCHAR(128) NOT NULL,
    PRIMARY KEY (scheme_id, plan_id)
);
CREATE INDEX idx_sspl_plan ON scheduling_scheme_plan_link(plan_id, scheme_id);

CREATE TABLE scheduling_scheme_task_link (
    scheme_id VARCHAR(128) NOT NULL,
    task_id VARCHAR(128) NOT NULL,
    PRIMARY KEY (scheme_id, task_id)
);
CREATE INDEX idx_sstl_task ON scheduling_scheme_task_link(task_id, scheme_id);

INSERT INTO scheduling_scheme_task_link (scheme_id, task_id)
SELECT id, task_id FROM scheduling_scheme WHERE task_id IS NOT NULL AND task_id <> '';

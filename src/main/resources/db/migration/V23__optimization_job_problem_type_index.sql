-- V23: optimization_job 增加 problem_type 列与队列扫描复合索引（兼容 MySQL 8.4 与 H2 MODE=MySQL，严禁使用 ADD COLUMN IF NOT EXISTS）

ALTER TABLE optimization_job ADD COLUMN problem_type VARCHAR(32) NULL;
CREATE INDEX idx_optimization_job_state_type_created ON optimization_job(state, problem_type, created_at, id);

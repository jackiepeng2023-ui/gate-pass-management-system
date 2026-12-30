-- 效能索引。
-- 以兩年以上的資料量（20 萬張放行單、80 萬筆稽核紀錄）實測後補上：
-- 全公司清單的排序與深分頁、總務統計的日期區間、警衛近期查驗、稽核日誌依單號查詢。

-- 全部單位的清單依送審時間排序（總務的歷史查詢、深分頁）
CREATE INDEX ix_permits_submitted ON permits (submitted_at DESC, id DESC);

-- 總務統計：每日預計出廠、每日核准、紙本補登的出廠日期
CREATE INDEX ix_permits_expected_exit ON permits (expected_exit_date);
CREATE INDEX ix_permits_approved_at ON permits (approved_at) WHERE approved_at IS NOT NULL;
CREATE INDEX ix_permits_paper_exit ON permits (paper_exit_date) WHERE source = 'PAPER';

-- 稽核日誌依單號查詢（以單號開頭比對）
CREATE INDEX ix_audit_permit_no ON audit_events (permit_no text_pattern_ops) WHERE permit_no IS NOT NULL;

-- 警衛近期查驗紀錄（同一秒多筆時以編號決定先後）
DROP INDEX ix_gate_inspections_time;
CREATE INDEX ix_gate_inspections_time ON gate_inspections (inspected_at DESC, id DESC);

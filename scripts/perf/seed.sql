-- 效能測試用的大量歷史資料：20 萬張放行單（兩年）、約 50 萬筆貨品明細、80 萬筆稽核紀錄、19 萬筆查驗紀錄。
-- 只用於效能測試資料庫。稽核紀錄的雜湊值為填充值，載入後「驗證完整性」會回報不一致，屬預期結果。
-- 前提：資料庫已有示範組織（載入 database/gatepass_demo.sql 或以 DEMO_DATA=true 啟動過一次）。

BEGIN;

WITH src AS (
    SELECT g,
           date '2025-01-01' + (g % 725) AS d,
           g / 725 + 1 AS n,
           (ARRAY['瑞昇電子股份有限公司','立達車電工業','全盛物流有限公司','永進機械工業','宏遠精密工業','禾新科技',
                  '精測儀器校正中心','昇陽端子工業','大綠環保科技','聯興電線電纜','台中精機','順達快遞',
                  '冠宇塑膠','東陽模具','信邦電子','明興包材','鴻展五金','佳鼎線材','國聯貨運','中部堆高機'])[g % 20 + 1] AS rname,
           (ARRAY['出貨','出貨','出貨','送修','樣品','退貨','報廢','借用／展示'])[g % 8 + 1] AS purpose,
           (ARRAY['VENDOR','CUSTOMER','CUSTOMER','VENDOR'])[g % 4 + 1] AS rtype,
           CASE WHEN g % 50 = 0 THEN 'CANCELLED' WHEN g % 50 = 1 THEN 'EXPIRED' WHEN g % 50 = 2 THEN 'RETURNED'
                ELSE 'EXITED' END AS st
      FROM generate_series(1, 200000) g
), who AS (
    SELECT s.*,
           (ARRAY['1001','1002','1003'])[g % 3 + 1] AS emp,
           (ARRAY['王小明','林雅婷','張志豪'])[g % 3 + 1] AS ename,
           (ARRAY['D200','D300','D400'])[g % 3 + 1] AS dcode,
           (ARRAY['製造部','研發部','資材部'])[g % 3 + 1] AS dname,
           (ARRAY['2002','2004','2005'])[g % 3 + 1] AS appr,
           (ARRAY['李建國','吳俊賢','劉美玲'])[g % 3 + 1] AS aname,
           (ARRAY[2, 2, 1])[g % 3 + 1] AS alevel,
           ((d + time '08:00' + make_interval(mins => g % 540)) AT TIME ZONE 'Asia/Taipei') AS ts
      FROM src s
)
INSERT INTO permits (permit_no, source, status, applicant_emp_no, applicant_name, dept_code, dept_name, apply_date,
                     expected_exit_date, recipient_type, recipient_name, recipient_phone, purpose, remark,
                     approver_emp_no, approver_name, approver_level, submitted_at, approved_at, expires_at, exited_at,
                     exited_by_emp_no, exited_by_name, returned_at, returned_by_role, return_reason, cancelled_at,
                     cancel_reason, search_text, created_at, updated_at)
SELECT 'PF' || to_char(d, 'YYYYMMDD') || lpad(n::text, 4, '0'), 'ONLINE', st, emp, ename, dcode, dname, d, d, rtype,
       rname, '04-2345-6789', purpose, '', appr, aname, alevel, ts,
       CASE WHEN st IN ('EXITED', 'EXPIRED') THEN ts + interval '35 minutes' END,
       CASE WHEN st IN ('EXITED', 'EXPIRED') THEN ((d + 4)::timestamp AT TIME ZONE 'Asia/Taipei') END,
       CASE WHEN st = 'EXITED' THEN ts + interval '2 hours' END,
       CASE WHEN st = 'EXITED' THEN '3001' END, CASE WHEN st = 'EXITED' THEN '張志明' END,
       CASE WHEN st = 'RETURNED' THEN ts + interval '40 minutes' END, CASE WHEN st = 'RETURNED' THEN 'MANAGER' END,
       CASE WHEN st = 'RETURNED' THEN '數量與出貨通知單不符，請確認後重送' END,
       CASE WHEN st = 'CANCELLED' THEN ts + interval '20 minutes' END, CASE WHEN st = 'CANCELLED' THEN '客戶改期' END,
       lower('PF' || to_char(d, 'YYYYMMDD') || lpad(n::text, 4, '0') || ' ' || emp || ' ' || ename || ' ' || dname || ' '
             || rname || ' ' || purpose || ' 線束成品 wh-' || (g % 900 + 100) || ' 沖壓端子 t-' || (g % 300)),
       ts, ts + interval '2 hours'
  FROM who;

INSERT INTO permit_items (permit_id, line_no, name, spec, quantity, unit, remark)
SELECT p.id, l,
       (ARRAY['線束成品','沖壓端子','控制器線組','周轉箱'])[l],
       (ARRAY['WH-','T-','CH-','60L-'])[l] || (p.id % 900 + 100),
       (p.id * l) % 40 + 1,
       (ARRAY['箱','箱','條','個'])[l], NULL
  FROM permits p CROSS JOIN LATERAL generate_series(1, (p.id % 4)::int + 1) l
 WHERE p.permit_no LIKE 'PF%';

INSERT INTO gate_inspections (permit_id, permit_no, guard_emp_no, guard_name, method, result, reason, item_summary,
                              inspected_at)
SELECT id, permit_no, '3001', '張志明', 'SCAN', 'EXITED', NULL, '線束成品', exited_at
  FROM permits WHERE permit_no LIKE 'PF%' AND status = 'EXITED';

INSERT INTO audit_events (id, permit_id, permit_no, action, actor_emp_no, actor_name, actor_role, occurred_at, detail,
                          client_ip, prev_hash, hash)
SELECT 1000000 + row_number() OVER (ORDER BY p.id, a.k), p.id, p.permit_no, a.action,
       CASE a.k WHEN 1 THEN p.applicant_emp_no WHEN 2 THEN p.approver_emp_no WHEN 3 THEN p.applicant_emp_no ELSE '3001' END,
       CASE a.k WHEN 1 THEN p.applicant_name WHEN 2 THEN p.approver_name WHEN 3 THEN p.applicant_name ELSE '張志明' END,
       CASE a.k WHEN 1 THEN '經辦' WHEN 2 THEN '二級主管' WHEN 3 THEN '使用者' ELSE '警衛' END,
       p.submitted_at + make_interval(mins => a.k * 30), '{"效能測試":"填充資料"}', '10.0.0.8',
       repeat('0', 64), repeat('0', 64)
  FROM permits p
 CROSS JOIN (VALUES (1, 'SUBMITTED'), (2, 'APPROVED'), (3, 'PDF_GENERATED'), (4, 'EXIT_CONFIRMED')) AS a(k, action)
 WHERE p.permit_no LIKE 'PF%';

COMMIT;

ANALYZE permits, permit_items, audit_events, gate_inspections;

SELECT (SELECT count(*) FROM permits) AS permits, (SELECT count(*) FROM permit_items) AS items,
       (SELECT count(*) FROM audit_events) AS audit_events, (SELECT count(*) FROM gate_inspections) AS inspections,
       pg_size_pretty(pg_database_size(current_database())) AS database_size;

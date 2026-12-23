-- params: [2026-11-01, 2026-11-30, 华东, 华南]
-- columns: [pay_cvr]
-- warnings: []
WITH b AS (SELECT CAST(CAST(SUM(f.pay_user_cnt) AS DECIMAL(38, 10)) / NULLIF(CAST(SUM(f.visit_user_cnt) AS DECIMAL(38, 10)),
0) AS DECIMAL(38, 10)) AS pay_cvr FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt BETWEEN ? AND ? AND r.area IN (?, ?)),
m AS (SELECT MAX(pay_cvr) AS pay_cvr FROM b)
SELECT m.pay_cvr AS pay_cvr FROM m LIMIT 1000

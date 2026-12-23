-- params: [2026-11-01, 2026-11-30, 华东, 华南]
-- columns: [pay_cvr]
-- warnings: []
WITH b AS (SELECT CAST(CAST(SUM(CAST(f.pay_user_cnt AS DECIMAL(38, 10))) AS FLOAT) / NULLIF(CAST(SUM(CAST(f.visit_user_cnt AS DECIMAL(38, 10))) AS FLOAT),
0) AS FLOAT) AS pay_cvr FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt BETWEEN ? AND ? AND r.area IN (?, ?)),
m AS (SELECT MAX(pay_cvr) AS pay_cvr FROM b)
SELECT m.pay_cvr AS pay_cvr FROM m ORDER BY (SELECT NULL) OFFSET 0 ROWS FETCH NEXT 1000 ROWS ONLY

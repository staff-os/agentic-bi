-- params: [0, 0, 0, 2026-11-15, 2026-12-14, 华东, 华南, 0, 0, 0, 2026-10-16, 2026-11-14, 华东, 华南, -0.05]
-- columns: [area, gmv, pay_cvr, gmv_pop, gmv_pop_prev, pay_cvr_pop_diff, pay_cvr_pop_prev]
-- warnings: []
WITH b AS (SELECT r.area AS area, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_amount END) AS Nullable(Float64)) AS gmv, CAST(CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_user_cnt END) AS Nullable(Float64)) / NULLIF(CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.visit_user_cnt END) AS Nullable(Float64)),
0) AS Nullable(Float64)) AS pay_cvr, CAST(NULL AS Nullable(Float64)) AS gmv__prev_pop, CAST(NULL AS Nullable(Float64)) AS pay_cvr__prev_pop FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt BETWEEN CAST(? AS Date) AND CAST(? AS Date) AND r.area IN (?, ?) GROUP BY r.area
  UNION ALL
SELECT r.area AS area, CAST(NULL AS Nullable(Float64)) AS gmv, CAST(NULL AS Nullable(Float64)) AS pay_cvr, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_amount END) AS Nullable(Float64)) AS gmv__prev_pop, CAST(CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_user_cnt END) AS Nullable(Float64)) / NULLIF(CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.visit_user_cnt END) AS Nullable(Float64)),
0) AS Nullable(Float64)) AS pay_cvr__prev_pop FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt BETWEEN CAST(? AS Date) AND CAST(? AS Date) AND r.area IN (?, ?) GROUP BY r.area),
m AS (SELECT area, MAX(gmv) AS gmv, MAX(pay_cvr) AS pay_cvr, MAX(gmv__prev_pop) AS gmv__prev_pop, MAX(pay_cvr__prev_pop) AS pay_cvr__prev_pop FROM b GROUP BY area)
SELECT m.area AS area, m.gmv AS gmv, m.pay_cvr AS pay_cvr, (m.gmv / NULLIF(m.gmv__prev_pop, 0) - 1) AS gmv_pop, m.gmv__prev_pop AS gmv_pop_prev, (m.pay_cvr - m.pay_cvr__prev_pop) AS pay_cvr_pop_diff, m.pay_cvr__prev_pop AS pay_cvr_pop_prev FROM m WHERE (m.gmv / NULLIF(m.gmv__prev_pop, 0) - 1) < ? ORDER BY m.area ASC LIMIT 1000

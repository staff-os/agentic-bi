-- params: [0, 2026-11-01, 2026-11-30, 华东, 华南, 0, 2025-11-01, 2025-11-30, 华东, 华南, 1]
-- columns: [province, gmv, gmv_yoy, gmv_yoy_prev]
-- warnings: []
WITH b AS (SELECT r.province AS province, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_amount END) AS Nullable(Float64)) AS gmv, CAST(NULL AS Nullable(Float64)) AS gmv__prev_yoy FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt BETWEEN CAST(? AS Date) AND CAST(? AS Date) AND r.area IN (?, ?) GROUP BY r.province
  UNION ALL
SELECT r.province AS province, CAST(NULL AS Nullable(Float64)) AS gmv, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_amount END) AS Nullable(Float64)) AS gmv__prev_yoy FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt BETWEEN CAST(? AS Date) AND CAST(? AS Date) AND r.area IN (?, ?) GROUP BY r.province),
m AS (SELECT province, MAX(gmv) AS gmv, MAX(gmv__prev_yoy) AS gmv__prev_yoy FROM b GROUP BY province)
SELECT m.province AS province, m.gmv AS gmv, (m.gmv / NULLIF(m.gmv__prev_yoy, 0) - 1) AS gmv_yoy, m.gmv__prev_yoy AS gmv_yoy_prev FROM m WHERE (m.gmv / NULLIF(m.gmv__prev_yoy, 0) - 1) >= ? ORDER BY CASE WHEN (m.gmv / NULLIF(m.gmv__prev_yoy, 0) - 1) IS NULL THEN 1 ELSE 0 END ASC, (m.gmv / NULLIF(m.gmv__prev_yoy, 0) - 1) DESC LIMIT 10

-- params: [0, 2026-10-01, 2026-10-07, 华东, 华南, 0, 2025-10-01, 2025-10-08, 华东, 华南]
-- columns: [gmv, gmv_daily, gmv_yoy, gmv_yoy_prev]
-- warnings: [本期 7 天，对比期 8 天，天数不同会影响合计值的对比]
WITH b AS (SELECT CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_amount END) AS Nullable(Float64)) AS gmv, CAST(NULL AS Nullable(Float64)) AS gmv__prev_yoy FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt BETWEEN CAST(? AS Date) AND CAST(? AS Date) AND r.area IN (?, ?)
  UNION ALL
SELECT CAST(NULL AS Nullable(Float64)) AS gmv, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_amount END) AS Nullable(Float64)) AS gmv__prev_yoy FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt BETWEEN CAST(? AS Date) AND CAST(? AS Date) AND r.area IN (?, ?)),
m AS (SELECT MAX(gmv) AS gmv, MAX(gmv__prev_yoy) AS gmv__prev_yoy FROM b)
SELECT m.gmv AS gmv, (m.gmv / 7.0) AS gmv_daily, (m.gmv / NULLIF(m.gmv__prev_yoy, 0) - 1) AS gmv_yoy, m.gmv__prev_yoy AS gmv_yoy_prev FROM m LIMIT 1000

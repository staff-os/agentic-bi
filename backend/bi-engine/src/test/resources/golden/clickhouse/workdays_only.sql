-- params: [0, 0, 2026-11-01, 2026-11-30, 2026-11-01, 2026-11-07, 2026-11-08, 2026-11-14, 2026-11-15, 2026-11-21, 2026-11-22, 2026-11-28, 2026-11-29, 华东, 华南, 0, 0, 2026-10-01, 2026-10-31, 2026-10-01, 2026-10-02, 2026-10-03, 2026-10-04, 2026-10-05, 2026-10-06, 2026-10-07, 2026-10-11, 2026-10-17, 2026-10-18, 2026-10-24, 2026-10-25, 2026-10-31, 华东, 华南]
-- columns: [province, gmv, order_cnt, gmv_mom, gmv_mom_prev, order_cnt_mom, order_cnt_mom_prev]
-- warnings: [本期 21 天，对比期 18 天，天数不同会影响合计值的对比]
WITH b AS (SELECT r.province AS province, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_amount END) AS Nullable(Float64)) AS gmv, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.order_cnt END) AS Nullable(Float64)) AS order_cnt, CAST(NULL AS Nullable(Float64)) AS gmv__prev_mom, CAST(NULL AS Nullable(Float64)) AS order_cnt__prev_mom FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt BETWEEN CAST(? AS Date) AND CAST(? AS Date) AND f.dt NOT IN (CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date)) AND r.area IN (?, ?) GROUP BY r.province
  UNION ALL
SELECT r.province AS province, CAST(NULL AS Nullable(Float64)) AS gmv, CAST(NULL AS Nullable(Float64)) AS order_cnt, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_amount END) AS Nullable(Float64)) AS gmv__prev_mom, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.order_cnt END) AS Nullable(Float64)) AS order_cnt__prev_mom FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt BETWEEN CAST(? AS Date) AND CAST(? AS Date) AND f.dt NOT IN (CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date)) AND r.area IN (?, ?) GROUP BY r.province),
m AS (SELECT province, MAX(gmv) AS gmv, MAX(order_cnt) AS order_cnt, MAX(gmv__prev_mom) AS gmv__prev_mom, MAX(order_cnt__prev_mom) AS order_cnt__prev_mom FROM b GROUP BY province)
SELECT m.province AS province, m.gmv AS gmv, m.order_cnt AS order_cnt, (m.gmv / NULLIF(m.gmv__prev_mom, 0) - 1) AS gmv_mom, m.gmv__prev_mom AS gmv_mom_prev, (m.order_cnt / NULLIF(m.order_cnt__prev_mom, 0) - 1) AS order_cnt_mom, m.order_cnt__prev_mom AS order_cnt_mom_prev FROM m ORDER BY m.province ASC LIMIT 1000

-- params: [0, 0, 2026-12-01, 2026-12-15, 华东, 华南, 100000]
-- columns: [province, gmv, order_cnt, aov]
-- warnings: []
WITH b AS (SELECT r.province AS province, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_amount END) AS Nullable(Float64)) AS gmv, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.order_cnt END) AS Nullable(Float64)) AS order_cnt FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt BETWEEN CAST(? AS Date) AND CAST(? AS Date) AND r.area IN (?, ?) GROUP BY r.province),
m AS (SELECT province, MAX(gmv) AS gmv, MAX(order_cnt) AS order_cnt FROM b GROUP BY province)
SELECT m.province AS province, m.gmv AS gmv, m.order_cnt AS order_cnt, ((m.gmv / NULLIF(m.order_cnt, 0))) AS aov FROM m WHERE m.gmv > ? ORDER BY ((m.gmv / NULLIF(m.order_cnt, 0))) DESC LIMIT 5

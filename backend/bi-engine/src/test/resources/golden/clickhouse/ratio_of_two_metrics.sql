-- params: [0, 0, 2026-12-07, 2026-12-13, 华东, 华南, 0.05]
-- columns: [province, refund_amount, gmv, metric_ratio]
-- warnings: []
WITH b AS (SELECT r.province AS province, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.refund_amount END) AS Nullable(Float64)) AS refund_amount, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_amount END) AS Nullable(Float64)) AS gmv FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt BETWEEN CAST(? AS Date) AND CAST(? AS Date) AND r.area IN (?, ?) GROUP BY r.province),
m AS (SELECT province, MAX(refund_amount) AS refund_amount, MAX(gmv) AS gmv FROM b GROUP BY province)
SELECT m.province AS province, m.refund_amount AS refund_amount, m.gmv AS gmv, (m.refund_amount / NULLIF(m.gmv, 0)) AS metric_ratio FROM m WHERE (m.refund_amount / NULLIF(m.gmv, 0)) > ? ORDER BY CASE WHEN (m.refund_amount / NULLIF(m.gmv, 0)) IS NULL THEN 1 ELSE 0 END ASC, (m.refund_amount / NULLIF(m.gmv, 0)) DESC LIMIT 5

-- params: [0, 0, 2026-11-16, 2026-12-14, 华东, 华东, 华南]
-- columns: [channel, period, gmv, order_cnt]
-- warnings: []
WITH b AS (SELECT f.channel AS channel, TRUNC(TRUNC(f.dt),
'IW') AS period, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_amount END) AS NUMBER) AS gmv, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.order_cnt END) AS NUMBER) AS order_cnt FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt >= ? AND f.dt < ? AND r.area = ? AND r.area IN (?, ?) GROUP BY f.channel, TRUNC(TRUNC(f.dt),
'IW')),
m AS (SELECT channel, period, MAX(gmv) AS gmv, MAX(order_cnt) AS order_cnt FROM b GROUP BY channel, period)
SELECT m.channel AS channel, m.period AS period, m.gmv AS gmv, m.order_cnt AS order_cnt FROM m ORDER BY period ASC, channel ASC FETCH FIRST 1000 ROWS ONLY

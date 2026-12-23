-- params: [0, 0, 2026-11-16, 2026-12-13, 华东, 华东, 华南]
-- columns: [channel, period, gmv, order_cnt]
-- warnings: []
WITH b AS (SELECT f.channel AS channel, DATEADD(DAY, -(DATEDIFF(DAY, '19000101', f.dt) % 7),
CAST(f.dt AS DATE)) AS period, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_amount END) AS FLOAT) AS gmv, CAST(SUM(CAST(CASE WHEN f.is_test_account = ? THEN f.order_cnt END AS DECIMAL(38, 10))) AS FLOAT) AS order_cnt FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt BETWEEN ? AND ? AND r.area = ? AND r.area IN (?, ?) GROUP BY f.channel, DATEADD(DAY, -(DATEDIFF(DAY, '19000101', f.dt) % 7),
CAST(f.dt AS DATE))),
m AS (SELECT channel, period, MAX(gmv) AS gmv, MAX(order_cnt) AS order_cnt FROM b GROUP BY channel, period)
SELECT m.channel AS channel, m.period AS period, m.gmv AS gmv, m.order_cnt AS order_cnt FROM m ORDER BY period ASC, channel ASC OFFSET 0 ROWS FETCH NEXT 1000 ROWS ONLY

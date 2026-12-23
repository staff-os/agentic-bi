-- params: [0, 2026-12-07, 2026-12-14, 华东, 华南]
-- columns: [channel, gmv]
-- warnings: []
WITH b AS (SELECT f.channel AS channel, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_amount END) AS NUMBER) AS gmv FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt >= ? AND f.dt < ? AND r.area IN (?, ?) GROUP BY f.channel),
m AS (SELECT channel, MAX(gmv) AS gmv FROM b GROUP BY channel)
SELECT m.channel AS channel, m.gmv AS gmv FROM m ORDER BY gmv DESC FETCH FIRST 1000 ROWS ONLY

-- params: [0, 2026-10-01, 2026-12-01, 华东, 华南, 2026-10-01, 2026-12-01, 华东, 华南, 2026-10-01, 2026-12-01, 华东, 华南]
-- columns: [area, period, gmv, stock_qty]
-- warnings: [stock_qty 为半可加指标，沿时间取期末值]
WITH b AS (SELECT r.area AS area, TRUNC(TRUNC(f.dt),
'MM') AS period, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_amount END) AS NUMBER) AS gmv, CAST(NULL AS NUMBER) AS stock_qty FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt >= ? AND f.dt < ? AND r.area IN (?, ?) GROUP BY r.area, TRUNC(TRUNC(f.dt),
'MM')
  UNION ALL
SELECT r.area AS area, TRUNC(TRUNC(i.dt),
'MM') AS period, CAST(NULL AS NUMBER) AS gmv, CAST(SUM(i.stock_qty) AS NUMBER) AS stock_qty FROM fct_inventory_di i JOIN dim_region r ON i.region_code = r.region_code WHERE i.dt >= ? AND i.dt < ? AND r.area IN (?, ?) AND TRUNC(i.dt) IN (SELECT MAX(TRUNC(i.dt)) FROM fct_inventory_di i JOIN dim_region r ON i.region_code = r.region_code WHERE i.dt >= ? AND i.dt < ? AND r.area IN (?, ?) GROUP BY TRUNC(TRUNC(i.dt),
'MM')) GROUP BY r.area, TRUNC(TRUNC(i.dt),
'MM')),
m AS (SELECT area, period, MAX(gmv) AS gmv, MAX(stock_qty) AS stock_qty FROM b GROUP BY area, period)
SELECT m.area AS area, m.period AS period, m.gmv AS gmv, m.stock_qty AS stock_qty FROM m ORDER BY period ASC, area ASC FETCH FIRST 1000 ROWS ONLY

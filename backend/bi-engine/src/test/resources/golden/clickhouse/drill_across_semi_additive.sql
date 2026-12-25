-- params: [0, 2026-10-01, 2026-11-30, 华东, 华南, 2026-10-01, 2026-11-30, 华东, 华南, 2026-10-01, 2026-11-30, 华东, 华南]
-- columns: [area, period, gmv, stock_qty]
-- warnings: [stock_qty 为半可加指标，沿时间取期末值]
WITH b AS (SELECT r.area AS area, toStartOfMonth(f.dt) AS period, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_amount END) AS Nullable(Float64)) AS gmv, CAST(NULL AS Nullable(Float64)) AS stock_qty FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt BETWEEN CAST(? AS Date) AND CAST(? AS Date) AND r.area IN (?, ?) GROUP BY r.area, toStartOfMonth(f.dt)
  UNION ALL
SELECT r.area AS area, toStartOfMonth(i.dt) AS period, CAST(NULL AS Nullable(Float64)) AS gmv, CAST(SUM(i.stock_qty) AS Nullable(Float64)) AS stock_qty FROM fct_inventory_di i JOIN dim_region r ON i.region_code = r.region_code WHERE i.dt BETWEEN CAST(? AS Date) AND CAST(? AS Date) AND r.area IN (?, ?) AND i.dt IN (SELECT MAX(i.dt) FROM fct_inventory_di i JOIN dim_region r ON i.region_code = r.region_code WHERE i.dt BETWEEN CAST(? AS Date) AND CAST(? AS Date) AND r.area IN (?, ?) GROUP BY toStartOfMonth(i.dt)) GROUP BY r.area, toStartOfMonth(i.dt)),
m AS (SELECT area, period, MAX(gmv) AS gmv, MAX(stock_qty) AS stock_qty FROM b GROUP BY area, period)
SELECT m.area AS area, m.period AS period, m.gmv AS gmv, m.stock_qty AS stock_qty FROM m ORDER BY m.period ASC, m.area ASC LIMIT 1000

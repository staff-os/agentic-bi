-- params: [0, 2026-10-01, 2026-11-30, 华东, 华南, 2026-10-01, 2026-11-30, 华东, 华南, 2026-10-01, 2026-11-30, 华东, 华南]
-- columns: [area, period, gmv, stock_qty]
-- warnings: [stock_qty 为半可加指标，沿时间取期末值]
WITH b AS (SELECT r.area AS area, DATEFROMPARTS(YEAR(f.dt),
MONTH(f.dt),
1) AS period, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_amount END) AS FLOAT) AS gmv, CAST(NULL AS FLOAT) AS stock_qty FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt BETWEEN ? AND ? AND r.area IN (?, ?) GROUP BY r.area, DATEFROMPARTS(YEAR(f.dt),
MONTH(f.dt),
1)
  UNION ALL
SELECT r.area AS area, DATEFROMPARTS(YEAR(i.dt),
MONTH(i.dt),
1) AS period, CAST(NULL AS FLOAT) AS gmv, CAST(SUM(CAST(i.stock_qty AS DECIMAL(38, 10))) AS FLOAT) AS stock_qty FROM fct_inventory_di i JOIN dim_region r ON i.region_code = r.region_code WHERE i.dt BETWEEN ? AND ? AND r.area IN (?, ?) AND i.dt IN (SELECT MAX(i.dt) FROM fct_inventory_di i JOIN dim_region r ON i.region_code = r.region_code WHERE i.dt BETWEEN ? AND ? AND r.area IN (?, ?) GROUP BY DATEFROMPARTS(YEAR(i.dt),
MONTH(i.dt),
1)) GROUP BY r.area, DATEFROMPARTS(YEAR(i.dt),
MONTH(i.dt),
1)),
m AS (SELECT area, period, MAX(gmv) AS gmv, MAX(stock_qty) AS stock_qty FROM b GROUP BY area, period)
SELECT m.area AS area, m.period AS period, m.gmv AS gmv, m.stock_qty AS stock_qty FROM m ORDER BY period ASC, area ASC OFFSET 0 ROWS FETCH NEXT 1000 ROWS ONLY

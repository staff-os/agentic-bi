-- params: [2026-11-30, 2026-12-13, 2026-12-05, 2026-12-06, 2026-12-12, 2026-12-13, 华东, 华南, 2026-11-30, 2026-12-13, 2026-12-05, 2026-12-06, 2026-12-12, 2026-12-13, 华东, 华南]
-- columns: [period, stock_qty]
-- warnings: [stock_qty 为半可加指标，沿时间取期末值]
WITH b AS (SELECT toMonday(i.dt) AS period, CAST(SUM(i.stock_qty) AS Nullable(Float64)) AS stock_qty FROM fct_inventory_di i JOIN dim_region r ON i.region_code = r.region_code WHERE i.dt BETWEEN CAST(? AS Date) AND CAST(? AS Date) AND i.dt IN (CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date)) AND r.area IN (?, ?) AND i.dt IN (SELECT MAX(i.dt) FROM fct_inventory_di i JOIN dim_region r ON i.region_code = r.region_code WHERE i.dt BETWEEN CAST(? AS Date) AND CAST(? AS Date) AND i.dt IN (CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date),
CAST(? AS Date)) AND r.area IN (?, ?) GROUP BY toMonday(i.dt)) GROUP BY toMonday(i.dt)),
m AS (SELECT period, MAX(stock_qty) AS stock_qty FROM b GROUP BY period)
SELECT m.period AS period, m.stock_qty AS stock_qty FROM m ORDER BY m.period ASC LIMIT 1000

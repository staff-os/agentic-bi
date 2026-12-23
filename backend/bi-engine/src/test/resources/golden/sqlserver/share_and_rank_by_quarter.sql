-- params: [0, 2026-01-01, 2026-12-15, 华东, 华南, 0.1]
-- columns: [province, period, gmv, gmv_share, gmv_rank_top]
-- warnings: [占比、平均值和排名按当前筛选条件和你有权查看的数据计算]
WITH b AS (SELECT r.province AS province, DATEFROMPARTS(YEAR(f.dt),
(DATEPART(QUARTER, f.dt) - 1) * 3 + 1, 1) AS period, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_amount END) AS FLOAT) AS gmv FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt BETWEEN ? AND ? AND r.area IN (?, ?) GROUP BY r.province, DATEFROMPARTS(YEAR(f.dt),
(DATEPART(QUARTER, f.dt) - 1) * 3 + 1, 1)),
m AS (SELECT province, period, MAX(gmv) AS gmv FROM b GROUP BY province, period)
SELECT m.province AS province, m.period AS period, m.gmv AS gmv, (m.gmv / NULLIF(m.gmv__sum, 0)) AS gmv_share, ((m.gmv__rank - 1) * 1.0 / NULLIF(m.gmv__groups, 0)) AS gmv_rank_top FROM (SELECT m.*, COUNT(m.gmv) OVER (PARTITION BY m.period) AS gmv__groups, RANK() OVER (PARTITION BY m.period ORDER BY CASE WHEN m.gmv IS NULL THEN 1 ELSE 0 END, m.gmv DESC) AS gmv__rank, SUM(m.gmv) OVER (PARTITION BY m.period) AS gmv__sum FROM m) m WHERE ((m.gmv__rank - 1) * 1.0 / NULLIF(m.gmv__groups, 0)) < ? ORDER BY gmv_share DESC OFFSET 0 ROWS FETCH NEXT 1000 ROWS ONLY

-- params: [0, 2026-12-07, 2026-12-13, 华东, 华南, 0.1]
-- columns: [province, gmv, gmv_rank_bottom]
-- warnings: [占比、平均值和排名按当前筛选条件和你有权查看的数据计算]
WITH b AS (SELECT r.province AS province, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_amount END) AS Nullable(Float64)) AS gmv FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt BETWEEN CAST(? AS Date) AND CAST(? AS Date) AND r.area IN (?, ?) GROUP BY r.province),
m AS (SELECT province, MAX(gmv) AS gmv FROM b GROUP BY province)
SELECT m.province AS province, m.gmv AS gmv, ((m.gmv__rank_up - 1) * 1.0 / NULLIF(m.gmv__groups, 0)) AS gmv_rank_bottom FROM (SELECT m.*, COUNT(m.gmv) OVER () AS gmv__groups, RANK() OVER (ORDER BY CASE WHEN m.gmv IS NULL THEN 1 ELSE 0 END, m.gmv ASC) AS gmv__rank_up FROM m) m WHERE ((m.gmv__rank_up - 1) * 1.0 / NULLIF(m.gmv__groups, 0)) < ? ORDER BY m.gmv ASC LIMIT 1000

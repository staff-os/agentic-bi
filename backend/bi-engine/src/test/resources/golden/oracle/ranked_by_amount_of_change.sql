-- params: [0, 0, 0, 2026-12-07, 2026-12-14, 华东, 华南, 0, 0, 0, 2026-11-30, 2026-12-07, 华东, 华南, 0, 0]
-- columns: [province, gmv, pay_cvr, gmv_delta, gmv_wow, gmv_wow_prev, pay_cvr_wow_diff, pay_cvr_wow_prev]
-- warnings: []
WITH b AS (SELECT r.province AS province, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_amount END) AS NUMBER) AS gmv, CAST(CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_user_cnt END) AS NUMBER) / NULLIF(CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.visit_user_cnt END) AS NUMBER),
0) AS NUMBER) AS pay_cvr, CAST(NULL AS NUMBER) AS gmv__prev_wow, CAST(NULL AS NUMBER) AS pay_cvr__prev_wow FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt >= ? AND f.dt < ? AND r.area IN (?, ?) GROUP BY r.province
  UNION ALL
SELECT r.province AS province, CAST(NULL AS NUMBER) AS gmv, CAST(NULL AS NUMBER) AS pay_cvr, CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_amount END) AS NUMBER) AS gmv__prev_wow, CAST(CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.pay_user_cnt END) AS NUMBER) / NULLIF(CAST(SUM(CASE WHEN f.is_test_account = ? THEN f.visit_user_cnt END) AS NUMBER),
0) AS NUMBER) AS pay_cvr__prev_wow FROM fct_trade_di f JOIN dim_region r ON f.region_code = r.region_code WHERE f.dt >= ? AND f.dt < ? AND r.area IN (?, ?) GROUP BY r.province),
m AS (SELECT province, MAX(gmv) AS gmv, MAX(pay_cvr) AS pay_cvr, MAX(gmv__prev_wow) AS gmv__prev_wow, MAX(pay_cvr__prev_wow) AS pay_cvr__prev_wow FROM b GROUP BY province)
SELECT m.province AS province, m.gmv AS gmv, m.pay_cvr AS pay_cvr, (m.gmv - m.gmv__prev_wow) AS gmv_delta, (m.gmv / NULLIF(m.gmv__prev_wow, 0) - 1) AS gmv_wow, m.gmv__prev_wow AS gmv_wow_prev, (m.pay_cvr - m.pay_cvr__prev_wow) AS pay_cvr_wow_diff, m.pay_cvr__prev_wow AS pay_cvr_wow_prev FROM m WHERE ((m.gmv / NULLIF(m.gmv__prev_wow, 0) - 1) < ? AND (m.pay_cvr - m.pay_cvr__prev_wow) > ?) ORDER BY CASE WHEN (m.gmv - m.gmv__prev_wow) IS NULL THEN 1 ELSE 0 END ASC, gmv_delta ASC FETCH FIRST 5 ROWS ONLY

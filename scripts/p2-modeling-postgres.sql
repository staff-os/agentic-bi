-- 仅用于空白、隔离的 p2_model_eval 验收库。不要在业务库执行。
CREATE TABLE dim_shop (
    org INT, code INT, shop_name TEXT, PRIMARY KEY(org, code)
);
CREATE TABLE dim_zone (zone_code INT, title TEXT);
CREATE TABLE fct_line (
    line_id INT PRIMARY KEY, org_id INT, store_id INT, zone_code INT,
    dt DATE, order_amount DECIMAL(18,2),
    FOREIGN KEY(org_id,store_id) REFERENCES dim_shop(org,code)
);
COMMENT ON COLUMN fct_line.order_amount IS '订单金额';
INSERT INTO dim_shop VALUES (1,1,'A'),(2,1,'B');
INSERT INTO dim_zone VALUES (1,'X'),(1,'Y');
INSERT INTO fct_line VALUES
    (1,1,1,1,'2026-12-10',100),
    (2,2,1,1,'2026-12-10',50),
    (3,1,1,1,'2026-12-11',30);

-- 故意只用门店号会把两个组织的同号门店重复关联。
SELECT sum(order_amount) AS base_amount,
    (SELECT sum(order_amount) FROM fct_line LEFT JOIN dim_shop ON code=store_id) AS incomplete_join,
    (SELECT sum(order_amount) FROM fct_line LEFT JOIN dim_shop ON code=store_id AND org=org_id) AS correct_join
FROM fct_line;
SELECT shop_name,sum(order_amount)
FROM fct_line LEFT JOIN dim_shop ON code=store_id AND org=org_id
GROUP BY shop_name ORDER BY shop_name;

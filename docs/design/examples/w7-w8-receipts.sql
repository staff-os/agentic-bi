-- 仅在全新的 H2 内存库运行。除零表示断言失败。所有数据均为虚构。
CREATE TABLE orders_demo (order_id INT PRIMARY KEY, customer_id INT, amount DECIMAL(15,2));
CREATE TABLE payments_demo (payment_id INT PRIMARY KEY, order_id INT, customer_id INT,
    paid_on DATE, amount DECIMAL(15,2));
CREATE TABLE regions_demo (customer_id INT, area VARCHAR(10), starts DATE, ends DATE);
INSERT INTO orders_demo VALUES (1,7,100.00),(2,7,200.00);
INSERT INTO payments_demo VALUES
    (11,1,7,DATE '2026-03-10',40.00),
    (12,1,7,DATE '2026-03-15',60.00),
    (13,2,7,DATE '2026-03-20',120.00);
INSERT INTO regions_demo VALUES
    (7,'E',DATE '2026-01-01',DATE '2026-03-15'),
    (7,'S',DATE '2026-03-15',NULL);

-- 反例。按客户直接拼两张事实表，订单和回款会被重复计算。
SELECT 1 / CASE WHEN COUNT(*)=6 AND SUM(o.amount)=900 AND SUM(p.amount)=440 THEN 1 ELSE 0 END AS bad_join_reproduced
FROM orders_demo o JOIN payments_demo p ON o.customer_id=p.customer_id;

-- 相同客户粒度下各算各的，再对齐。此处不计算订单归属区域。
WITH branches AS (
    SELECT customer_id, SUM(amount) AS ordered, CAST(NULL AS DECIMAL(15,2)) AS paid
    FROM orders_demo GROUP BY customer_id
    UNION ALL
    SELECT customer_id, NULL, SUM(amount) FROM payments_demo GROUP BY customer_id
)
SELECT 1 / CASE WHEN COUNT(*)=1 AND MAX(ordered)=300 AND MAX(paid)=220 THEN 1 ELSE 0 END AS branch_totals
FROM (SELECT customer_id, SUM(ordered) AS ordered, SUM(paid) AS paid FROM branches GROUP BY customer_id) t;

-- 匹配数必须恰好为一。事实主键已由测试表约束保证唯一且非空。
CREATE VIEW matched_demo AS
SELECT p.payment_id, p.amount, r.area, r.customer_id AS matched_id
FROM payments_demo p LEFT JOIN regions_demo r ON p.customer_id=r.customer_id
    AND p.paid_on>=r.starts AND (r.ends IS NULL OR p.paid_on<r.ends);
CREATE VIEW invalid_demo AS
SELECT payment_id FROM matched_demo GROUP BY payment_id HAVING COUNT(matched_id)<>1;
SELECT 1 / CASE WHEN COUNT(*)=0 THEN 1 ELSE 0 END AS valid_ranges FROM invalid_demo;
SELECT 1 / CASE WHEN COUNT(*)=1 AND MAX(area)='S' THEN 1 ELSE 0 END AS boundary_ok
FROM matched_demo WHERE payment_id=12;

-- 对账控制数独立给定。交换两个区域，合计相同仍须发现两处差异。
CREATE TABLE controls_demo (area VARCHAR(10) PRIMARY KEY, expected DECIMAL(15,2));
INSERT INTO controls_demo VALUES ('E',40.00),('S',180.00);
CREATE VIEW actual_demo AS SELECT area, SUM(amount) AS paid FROM matched_demo GROUP BY area;
CREATE VIEW diff_demo AS
SELECT a.area FROM actual_demo a LEFT JOIN controls_demo c ON a.area=c.area
WHERE c.area IS NULL OR a.paid IS NULL OR c.expected IS NULL OR a.paid<>c.expected
UNION ALL
SELECT c.area FROM controls_demo c LEFT JOIN actual_demo a ON a.area=c.area WHERE a.area IS NULL;
SELECT 1 / CASE WHEN COUNT(*)=0 THEN 1 ELSE 0 END AS initial_match FROM diff_demo;
UPDATE controls_demo SET expected=CASE WHEN area='E' THEN 180 ELSE 40 END;
SELECT 1 / CASE WHEN COUNT(*)=2 AND (SELECT SUM(expected) FROM controls_demo)=(SELECT SUM(paid) FROM actual_demo)
    THEN 1 ELSE 0 END AS swapped FROM diff_demo;
UPDATE controls_demo SET area='N' WHERE area='S';
SELECT 1 / CASE WHEN COUNT(*)=3 THEN 1 ELSE 0 END AS missing_extra FROM diff_demo;

-- 制造重叠，再制造空档。直接断言匹配失败，禁止用失真的结果对账。
UPDATE regions_demo SET ends=DATE '2026-03-16' WHERE area='E';
SELECT 1 / CASE WHEN COUNT(*)=1 AND MIN(payment_id)=12 THEN 1 ELSE 0 END AS overlapping FROM invalid_demo;
UPDATE regions_demo SET ends=DATE '2026-03-10' WHERE area='E';
SELECT 1 / CASE WHEN COUNT(*)=1 AND MIN(payment_id)=11 THEN 1 ELSE 0 END AS missing FROM invalid_demo;
